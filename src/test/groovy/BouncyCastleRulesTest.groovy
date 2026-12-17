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
import groovy.transform.CompileStatic
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource

import java.util.stream.Stream

@CompileStatic
class BouncyCastleRulesTest {
    @TempDir
    File projectDir

    @ParameterizedTest(name = '{0}, {1}, reversed={2}')
    @MethodSource('families')
    void 'JDK and LTS flavors resolve every subset without introducing replacements'(String family, String plugin, boolean reverse) {
        def flavors = ['jdk14', 'jdk15on', 'jdk15to18', 'jdk18on', 'lts8on']
        def versions = ['1.70', '1.70', '1.76', '1.78.1', '2.73.14']
        List<List<String>> requests = []
        List<Set<String>> expected = []
        for (int mask = 1; mask < (1 << flavors.size()); mask++) {
            List<String> modules = []
            int winner = 0
            for (int index = 0; index < flavors.size(); index++) {
                if ((mask & (1 << index)) != 0) {
                    modules.add("${family}-${flavors[index]}:${versions[index]}".toString())
                    winner = index
                }
            }
            requests.add(modules)
            expected.add(artifacts(family, flavors[winner], versions[winner]))
        }
        resolve(plugin, requests, expected, reverse)
    }

    @Test
    void 'LTS wins even when the regular release has a newer API baseline'() {
        resolve('java-library', [
                ['bcpkix-jdk18on:1.87', 'bcpkix-lts8on:2.73.14'],
                ['bcpkix-lts8on:2.73.14', 'bcpkix-jdk18on:1.87']
        ], Collections.nCopies(2, artifacts('bcpkix', 'lts8on', '2.73.14')), false, true)
    }

    @Test
    void 'extended providers replace regular providers without requiring the newest JDK flavor'() {
        resolve('java-library', [
                ['bcprov-jdk15on:1.70', 'bcprov-ext-jdk15on:1.70'],
                ['bcprov-ext-jdk15on:1.70', 'bcprov-jdk15on:1.70'],
                ['bcprov-jdk15on:1.70', 'bcprov-ext-jdk15to18:1.77'],
                ['bcpkix-jdk18on:1.77', 'bcprov-ext-jdk18on:1.77'],
                ['bcprov-ext-jdk18on:1.77'],
                ['bcprov-ext-jdk18on:1.77', 'bcprov-lts8on:2.73.14'],
                ['bcprov-lts8on:2.73.14', 'bcprov-ext-jdk18on:1.77']
        ], [
                ['bcprov-ext-jdk15on-1.70.jar'] as Set<String>,
                ['bcprov-ext-jdk15on-1.70.jar'] as Set<String>,
                ['bcprov-ext-jdk15to18-1.77.jar'] as Set<String>,
                ['bcpkix-jdk18on-1.77.jar', 'bcutil-jdk18on-1.77.jar', 'bcprov-ext-jdk18on-1.77.jar'] as Set<String>,
                ['bcprov-ext-jdk18on-1.77.jar'] as Set<String>,
                ['bcprov-lts8on-2.73.14.jar'] as Set<String>,
                ['bcprov-lts8on-2.73.14.jar'] as Set<String>
        ], false)
    }

    @ParameterizedTest(name = 'reversed={0}')
    @ValueSource(booleans = [false, true])
    void 'extended providers deduplicate every regular JDK flavor'(boolean reverse) {
        def regular = ['jdk12:130', 'jdk14:1.70', 'jdk15:1.46', 'jdk15+:1.46',
                       'jdk16:1.46', 'jdk15on:1.70', 'jdk15to18:1.77', 'jdk18on:1.77']
        def extended = ['jdk14:1.76', 'jdk15:1.46', 'jdk16:1.46',
                        'jdk15on:1.70', 'jdk15to18:1.77', 'jdk18on:1.77']
        List<List<String>> requests = []
        List<Set<String>> expected = []
        regular.each { String from ->
            extended.each { String to ->
                requests.add(["bcprov-${from}".toString(), "bcprov-ext-${to}".toString()])
                expected.add(["bcprov-ext-${to.replace(':', '-')}.jar".toString()] as Set<String>)
            }
        }
        resolve('java-library', requests, expected, reverse)
    }

    @Test
    void 'extended provider relocations retain normal version conflict resolution'() {
        resolve('java', [
                ['bcprov-ext-jdk18on:1.78.1'],
                ['bcprov-ext-jdk18on:1.78.1', 'bcprov-jdk18on:1.79'],
                ['bcprov-jdk18on:1.79', 'bcprov-ext-jdk18on:1.78.1']
        ], [
                ['bcprov-jdk18on-1.78.1.jar'] as Set<String>,
                ['bcprov-jdk18on-1.79.jar'] as Set<String>,
                ['bcprov-jdk18on-1.79.jar'] as Set<String>
        ], false)
    }

    @Test
    void 'mixed companion dependencies also deduplicate their transitive providers and utilities'() {
        resolve('java-library', [
                ['bcpkix-jdk15on:1.70', 'bcpg-jdk15to18:1.76', 'bctls-jdk18on:1.78.1'],
                ['bcpkix-jdk15on:1.70', 'bcpg-lts8on:2.73.14', 'bctls-jdk18on:1.78.1'],
                ['bctls-jdk18on:1.78.1', 'bcpg-lts8on:2.73.14', 'bcpkix-jdk15on:1.70']
        ], [
                ['bcpkix-jdk15on-1.70.jar', 'bcpg-jdk15to18-1.76.jar', 'bctls-jdk18on-1.78.1.jar',
                 'bcutil-jdk18on-1.78.1.jar', 'bcprov-jdk18on-1.78.1.jar'] as Set<String>,
                ['bcpkix-jdk15on-1.70.jar', 'bcpg-lts8on-2.73.14.jar', 'bctls-jdk18on-1.78.1.jar',
                 'bcutil-lts8on-2.73.14.jar', 'bcprov-lts8on-2.73.14.jar'] as Set<String>,
                ['bcpkix-jdk15on-1.70.jar', 'bcpg-lts8on-2.73.14.jar', 'bctls-jdk18on-1.78.1.jar',
                 'bcutil-lts8on-2.73.14.jar', 'bcprov-lts8on-2.73.14.jar'] as Set<String>
        ], false)
    }

    private void resolve(String plugin, List<List<String>> requests, List<Set<String>> expected, boolean reverse, boolean reuse = false) {
        def rulesDir = new File('src/main/resources').absoluteFile
        new File(projectDir, 'settings.gradle').text = "rootProject.name = 'bouncycastle-rules'"
        def build = new StringBuilder("""
            plugins {
                id '${plugin}'
                id 'com.netflix.nebula.resolution-rules'
            }
            repositories { mavenCentral() }
            dependencies {
                resolutionRules files(fileTree('${rulesDir}').matching {
                    include 'replace-bouncycastle-with-*.json'
                }.files.sort { it.name }${reverse ? '.reverse()' : ''})
            }
        """)
        List<String> tasks = []
        requests.eachWithIndex { List<String> modules, int index ->
            build.append("\nsourceSets.create('case${index}')\n")
            (reverse ? modules.reverse() : modules).each { String module ->
                build.append("dependencies.add('case${index}Implementation', 'org.bouncycastle:${module}')\n")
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
        if (reuse) {
            assert runner.build().output.contains('Reusing configuration cache')
        }
        requests.eachWithIndex { List<String> modules, int index ->
            ['Compile', 'Runtime'].each { String classpath ->
                def files = new File(projectDir, "build/${index}/${classpath}").list() as Set<String>
                assert files == expected[index]: "${plugin} ${classpath}, requested ${modules}: expected ${expected[index]}, got ${files}"
            }
        }
    }

    private static Set<String> artifacts(String family, String flavor, String version) {
        Set<String> modules = [family, 'bcprov'] as Set<String>
        if (family in ['bcpkix', 'bctls'] || (family == 'bcpg' && flavor in ['jdk18on', 'lts8on'])) {
            modules.add('bcutil')
        }
        modules.collect { "${it}-${flavor}-${version}.jar".toString() }.toSet()
    }

    static Stream<Arguments> families() {
        List<Arguments> cases = []
        ['bcprov', 'bcutil', 'bcpkix', 'bcpg', 'bctls'].each { String family ->
            ['java', 'java-library'].each { String plugin ->
                [false, true].each { boolean reverse ->
                    cases.add(Arguments.of(family, plugin, reverse))
                }
            }
        }
        cases.stream()
    }
}
