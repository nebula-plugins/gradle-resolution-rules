/*
 * Copyright 2026 Netflix, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import groovy.transform.CompileStatic
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

import java.util.zip.ZipFile

@CompileStatic
class JcipRulesTest {
    private static final String ORIGINAL = 'net.jcip:jcip-annotations:1.0'
    private static final String APACHE = 'com.github.stephenc.jcip:jcip-annotations:1.0-1'
    private static final String FINDBUGS = 'com.google.code.findbugs:annotations:3.0.1'
    private static final Set<String> ANNOTATIONS = ['GuardedBy', 'Immutable', 'NotThreadSafe', 'ThreadSafe'] as Set<String>

    @TempDir
    File projectDir

    @ParameterizedTest(name = 'reverse rules={0}')
    @ValueSource(booleans = [false, true])
    void 'every subset and declaration order selects one JCIP provider without introducing dependencies'(boolean reverseRules) {
        List<List<String>> requests = []
        def modules = [ORIGINAL, APACHE, FINDBUGS]
        for (int mask = 1; mask < (1 << modules.size()); mask++) {
            List<String> subset = []
            for (int index = 0; index < modules.size(); index++) {
                if ((mask & (1 << index)) != 0) {
                    subset.add(modules[index])
                }
            }
            requests.addAll(subset.permutations().collect { List<String> permutation -> new ArrayList<String>(permutation) })
        }
        resolve(requests, requests.collect { List<String> requested ->
            requested.contains(FINDBUGS) ? FINDBUGS : requested.contains(APACHE) ? APACHE : ORIGINAL
        }, reverseRules)
    }

    @Test
    void 'FindBugs releases retain their own annotations and replace transitive JCIP dependencies'() {
        def versions = ['2.0.2', '2.0.3', '3.0.0', '3.0.1', '3.0.1u1', '3.0.1u2']
        def findbugs = versions.collect { "com.google.code.findbugs:annotations:${it}".toString() }
        resolve(findbugs.collect { [APACHE, ORIGINAL, it] }, findbugs, false)
    }

    private void resolve(List<List<String>> requests, List<String> expected, boolean reverseRules) {
        def rule = (Map<String, Object>) new JsonSlurper().parse(new File('src/main/resources/replace-jcip.json'))
        if (reverseRules) {
            rule.put('replace', ((List<?>) rule.get('replace')).reverse())
        }
        new File(projectDir, 'replace-jcip.json').text = JsonOutput.toJson(rule)
        new File(projectDir, 'settings.gradle').text = "rootProject.name = 'jcip-rules'"
        def build = new StringBuilder('''
            plugins {
                id 'java-library'
                id 'com.netflix.nebula.resolution-rules'
            }
            repositories { mavenCentral() }
            dependencies { resolutionRules files('replace-jcip.json') }
        ''')
        List<String> tasks = []
        requests.eachWithIndex { List<String> modules, int index ->
            build.append("\nsourceSets.create('case${index}')\n")
            modules.each { String module ->
                build.append("dependencies.add('case${index}Implementation', '${module}')\n")
            }
            ['Compile', 'Runtime'].each { String classpath ->
                def task = "resolve${index}${classpath}".toString()
                tasks.add(task)
                build.append("""
                    tasks.register('${task}', Sync) {
                        from configurations.case${index}${classpath}Classpath
                        into layout.buildDirectory.dir('${index}/${classpath}')
                    }
                """)
            }
        }
        build.append("\ntasks.register('resolveArtifacts') { dependsOn ${tasks.collect { "'${it}'" }.join(', ')} }\n")
        new File(projectDir, 'build.gradle').text = build.toString()
        def runner = GradleRunner.create()
                .withProjectDir(projectDir)
                .withPluginClasspath()
                .withArguments('resolveArtifacts', '--configuration-cache', '--configuration-cache-problems=fail',
                        '--no-watch-fs', '--max-workers=2', '--stacktrace')
        runner.build()
        assert runner.build().output.contains('Reusing configuration cache')

        requests.eachWithIndex { List<String> modules, int index ->
            ['Compile', 'Runtime'].each { String classpath ->
                def jars = new File(projectDir, "build/${index}/${classpath}").listFiles().toList()
                def providers = jars.findAll { File jar ->
                    new ZipFile(jar).withCloseable { ZipFile zip -> zip.getEntry('net/jcip/annotations/ThreadSafe.class') != null }
                }
                def parts = expected[index].split(':')
                assert providers*.name == ["${parts[1]}-${parts[2]}.jar".toString()]: "${classpath}, requested ${modules}"
                new ZipFile(providers[0]).withCloseable { ZipFile zip ->
                    def types = Collections.list(zip.entries()).findAll {
                        it.name.startsWith('net/jcip/annotations/') && it.name.endsWith('.class')
                    }.collect { it.name.tokenize('/').last().replace('.class', '') }.toSet()
                    assert types == ANNOTATIONS
                    if (expected[index].startsWith('com.google.code.findbugs:')) {
                        assert zip.getEntry('edu/umd/cs/findbugs/annotations/SuppressFBWarnings.class') != null
                    }
                }
                if (!modules.any { it.startsWith('com.google.code.findbugs:') }) {
                    assert jars.size() == 1
                }
            }
        }
    }
}
