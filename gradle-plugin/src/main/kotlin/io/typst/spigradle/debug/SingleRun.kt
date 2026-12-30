/*
 * Copyright (c) 2026 Spigradle contributors.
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

package io.typst.spigradle.debug

import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.execution.TaskExecutionGraph
import org.gradle.api.provider.Provider

/**
 * Lets `./gradlew runPaper` start one server, although Gradle runs the task in every project that has it: the server of the
 * project that has the plugins of all the others.
 *
 * Nothing changes for the tasks that are requested with the path of a project, e.g. `:shop:runPaper`.
 */
internal object SingleRun {
    private const val PROPERTY_NAME = "io.typst.spigradle.singleRun"

    /**
     * @param serverProjects the paths of the projects whose plugins are on the server of [project]
     */
    fun register(project: Project, taskNames: List<String>, serverProjects: Provider<Set<String>>) {
        val gradle = project.gradle
        val properties = gradle.extensions.extraProperties
        // Only classes of the JDK and Gradle: each project may have loaded its own classes of Spigradle.
        // The keys are the paths of the tasks, the values are the path of the project and serverProjects
        @Suppress("UNCHECKED_CAST")
        val entries = if (properties.has(PROPERTY_NAME)) {
            properties[PROPERTY_NAME] as MutableMap<String, Map.Entry<String, Provider<Set<String>>>>
        } else {
            linkedMapOf<String, Map.Entry<String, Provider<Set<String>>>>().also { created ->
                properties[PROPERTY_NAME] = created
                val requestedNames = gradle.startParameter.taskNames
                gradle.taskGraph.whenReady {
                    findRequestedByName(this, created.keys, requestedNames).forEach { select(this, it, created) }
                }
            }
        }
        for (name in taskNames) {
            entries[project.absoluteProjectPath(name)] =
                java.util.AbstractMap.SimpleImmutableEntry(project.buildTreePath, serverProjects)
        }
    }

    /**
     * Finds the tasks in [taskPaths] that are in [graph] only because Gradle runs a name in every project, by their names.
     */
    private fun findRequestedByName(
        graph: TaskExecutionGraph,
        taskPaths: Set<String>,
        requestedNames: List<String>,
    ): List<List<Task>> {
        val tasks = graph.allTasks.filter { it.path in taskPaths }
        if (tasks.size < 2) return emptyList()
        val dependencies = graph.allTasks.flatMapTo(hashSetOf()) { graph.getDependencies(it) }
        val requestedPaths = requestedNames.filter { ':' in it }.map { ":" + it.removePrefix(":") }
        return tasks.filter { task -> task !in dependencies && requestedPaths.none { task.path.endsWith(it) } }
            .groupBy { it.name }.values.filter { it.size > 1 }
    }

    private fun select(
        graph: TaskExecutionGraph,
        tasks: List<Task>,
        entries: Map<String, Map.Entry<String, Provider<Set<String>>>>,
    ) {
        val projects = tasks.map { entries.getValue(it.path).key }.sorted()
        val (selected, missing) = tasks.sortedBy { it.path }.map { task ->
            val (path, serverProjects) = entries.getValue(task.path)
            task to projects - serverProjects.get() - path
        }.minBy { it.second.size }
        if (missing.isNotEmpty()) {
            throw GradleException(
                "'${selected.name}' runs only one server, but none has the plugins of all the projects: ${projects.joinToString()}. " +
                        "Choose one, e.g. '${selected.path}', which is without ${missing.joinToString()}. To have them on its server " +
                        "too, add them to the '${selected.project.path}' project with 'compileOnly' or 'runPaperOnly'."
            )
        }
        val others = projects - entries.getValue(selected.path).key
        selected.logger.lifecycle("Only ${selected.path} runs, its server has the plugins of ${others.joinToString()} too")
        (tasks - selected).forEach { skip(graph, it) }
    }

    /**
     * Skips [task] and what only prepares it, but not what builds the plugin, which the other server needs.
     */
    private fun skip(graph: TaskExecutionGraph, task: Task) {
        task.enabled = false
        graph.getDependencies(task).filter { it.project == task.project && it.group == task.group }.forEach { skip(graph, it) }
    }
}
