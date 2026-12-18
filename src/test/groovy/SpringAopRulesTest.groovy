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

import java.lang.reflect.Modifier
import java.util.zip.ZipFile

@CompileStatic
class SpringAopRulesTest {
    private static final String ALLIANCE = 'aopalliance:aopalliance:1.0'
    private static final Set<String> API = [
            'org.aopalliance.aop.Advice', 'org.aopalliance.aop.AspectException',
            'org.aopalliance.intercept.Interceptor', 'org.aopalliance.intercept.Joinpoint',
            'org.aopalliance.intercept.Invocation', 'org.aopalliance.intercept.MethodInvocation',
            'org.aopalliance.intercept.ConstructorInvocation', 'org.aopalliance.intercept.MethodInterceptor',
            'org.aopalliance.intercept.ConstructorInterceptor'
    ] as Set<String>

    @TempDir
    File projectDir

    @Test
    void 'opted in Spring AOP replaces AOP Alliance only when both are present'() {
        def versions = ['4.3.0.RELEASE', '4.3.30.RELEASE', '5.0.0.RELEASE', '5.3.39',
                        '6.0.0', '6.2.19', '7.0.11', '7.1.1']
        List<List<String>> requests = [[ALLIANCE]]
        List<Set<String>> expected = [['aopalliance-1.0.jar'] as Set<String>]
        versions.each { String version ->
            def spring = "org.springframework:spring-aop:${version}".toString()
            requests.addAll([[spring], [ALLIANCE, spring], [spring, ALLIANCE]])
            expected.addAll(Collections.nCopies(3, ["spring-aop-${version}.jar".toString()] as Set<String>))
        }
        resolve(requests, expected, true)
    }

    @Test
    void 'the optional rule leaves older Spring valid and modern Spring unchanged by default'() {
        resolve([
                [ALLIANCE],
                ['org.springframework:spring-aop:4.2.9.RELEASE'],
                [ALLIANCE, 'org.springframework:spring-aop:7.0.11']
        ], [
                ['aopalliance-1.0.jar'] as Set<String>,
                ['aopalliance-1.0.jar'] as Set<String>,
                ['aopalliance-1.0.jar', 'spring-aop-7.0.11.jar'] as Set<String>
        ], false)
    }

    private void resolve(List<List<String>> requests, List<Set<String>> expected, boolean enabled) {
        def rule = new File('src/main/resources/optional-spring-aop.json').absoluteFile
        new File(projectDir, 'settings.gradle').text = "rootProject.name = 'spring-aop-rules'"
        def build = new StringBuilder("""
            plugins {
                id 'java-library'
                id 'com.netflix.nebula.resolution-rules'
            }
            repositories { mavenCentral() }
            dependencies { resolutionRules files('${rule}') }
            ${enabled ? "nebulaResolutionRules { optional = ['spring-aop'] }" : ''}
            dependencyLocking { lockAllConfigurations() }
        """)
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
        def args = ['resolveArtifacts', '--configuration-cache', '--configuration-cache-problems=fail',
                    '--no-watch-fs', '--max-workers=2', '--stacktrace']
        def runner = GradleRunner.create().withProjectDir(projectDir).withPluginClasspath()
        runner.withArguments(args + ['--write-locks']).build()
        assert new File(projectDir, 'gradle.lockfile').isFile()
        runner.withArguments(args).build()
        assert runner.build().output.contains('Reusing configuration cache')

        def original = new File(projectDir, 'build/0/Compile/aopalliance-1.0.jar')
        requests.eachWithIndex { List<String> modules, int index ->
            ['Compile', 'Runtime'].each { String classpath ->
                def jars = new File(projectDir, "build/${index}/${classpath}").listFiles().toList()
                def providers = jars.findAll { File jar ->
                    new ZipFile(jar).withCloseable { ZipFile zip -> zip.getEntry('org/aopalliance/aop/Advice.class') != null }
                }
                assert providers*.name.toSet() == expected[index]: "${classpath}, requested ${modules}"
                providers.each { File jar ->
                    new ZipFile(jar).withCloseable { ZipFile zip ->
                        def types = Collections.list(zip.entries()).findAll {
                            it.name.startsWith('org/aopalliance/') && it.name.endsWith('.class') && !it.name.endsWith('package-info.class')
                        }.collect { it.name.replace('/', '.').replace('.class', '') }.toSet()
                        assert types == API
                    }
                    assertCompatible(original, jar)
                }
                if (modules == [ALLIANCE]) {
                    assert jars*.name == ['aopalliance-1.0.jar']
                }
            }
        }
    }

    private static void assertCompatible(File original, File replacement) {
        new URLClassLoader([original.toURI().toURL()] as URL[], (ClassLoader) null).withCloseable { URLClassLoader before ->
            new URLClassLoader([replacement.toURI().toURL()] as URL[], (ClassLoader) null).withCloseable { URLClassLoader after ->
                API.each { String name ->
                    def source = before.loadClass(name)
                    def target = after.loadClass(name)
                    assert source.isInterface() == target.isInterface()
                    assert source.superclass?.name == target.superclass?.name
                    assert source.interfaces*.name.toSet() == target.interfaces*.name.toSet()
                    source.methods.each { method ->
                        def parameters = method.parameterTypes.collect { it.isPrimitive() ? it : Class.forName(it.name, false, after) } as Class<?>[]
                        def replaced = target.getMethod(method.name, parameters)
                        assert replaced.returnType.name == method.returnType.name
                        assert Modifier.isStatic(replaced.modifiers) == Modifier.isStatic(method.modifiers)
                    }
                    source.constructors.each { constructor ->
                        def parameters = constructor.parameterTypes.collect { Class.forName(it.name, false, after) } as Class<?>[]
                        assert target.getConstructor(parameters) != null
                    }
                }
            }
        }
    }
}
