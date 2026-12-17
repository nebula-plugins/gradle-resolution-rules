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
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

import java.util.stream.Stream

@CompileStatic
class JcipRulesTest {
    @TempDir
    File projectDir

    @ParameterizedTest(name = '{0}')
    @MethodSource('requests')
    void 'JCIP implementations conflict resolve without introducing dependencies'(String scenario, List<String> requested, String selected) {
        def rulesDir = new File('src/main/resources').absoluteFile
        new File(projectDir, 'settings.gradle').text = "rootProject.name = 'jcip-rules'"
        new File(projectDir, 'build.gradle').text = """
            plugins {
                id 'java'
                id 'com.netflix.nebula.resolution-rules'
            }
            repositories { mavenCentral() }
            dependencies {
                ${requested.collect { "implementation '${it}'" }.join('\n')}
                resolutionRules fileTree('${rulesDir}').include('replace-jcip.json')
            }
            tasks.register('resolvedJcip') {
                doLast {
                    [configurations.compileClasspath, configurations.runtimeClasspath].each { configuration ->
                        def components = configuration.incoming.artifacts.artifacts.collect {
                            it.id.componentIdentifier.displayName
                        }.sort()
                        println "\${configuration.name}: \${components.join(', ')}"
                    }
                }
            }
        """

        def result = GradleRunner.create()
                .withProjectDir(projectDir)
                .withPluginClasspath()
                .withArguments('resolvedJcip', '--no-configuration-cache', '--no-watch-fs', '--max-workers=2')
                .build()

        assert result.output.contains("compileClasspath: ${selected}\n")
        assert result.output.contains("runtimeClasspath: ${selected}\n")
    }

    static Stream<Arguments> requests() {
        def original = 'net.jcip:jcip-annotations:1.0'
        def apache = 'com.github.stephenc.jcip:jcip-annotations:1.0-1'
        Stream.of(
                Arguments.of('original only', [original], original),
                Arguments.of('Apache implementation only', [apache], apache),
                Arguments.of('both implementations', [original, apache], apache),
                Arguments.of('both implementations in reverse order', [apache, original], apache)
        )
    }
}
