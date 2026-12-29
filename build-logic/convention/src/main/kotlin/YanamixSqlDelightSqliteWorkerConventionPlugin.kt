import app.cash.sqldelight.gradle.SqlDelightTask
import java.io.File
import java.io.Serializable
import org.gradle.api.Action
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.tasks.testing.Test
import org.gradle.workers.WorkerExecutor

class YanamixSqlDelightSqliteWorkerConventionPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        project.pluginManager.withPlugin("app.cash.sqldelight") {
            val sqliteNativeTmpDir = project.providers.gradleProperty("yanamix.sqlite.tmpdir")
                .orElse(project.providers.environmentVariable("YANAMIX_SQLITE_TMPDIR"))
                .orElse(project.layout.buildDirectory.dir("sqlite-native").map { it.asFile.absolutePath })
                .get()
                .let(::File)
                .also { it.mkdirs() }

            project.tasks.withType(Test::class.java).configureEach {
                // sqlite-jdbc creates a native DLL and UUID .dll.lck marker in org.sqlite.tmpdir.
                // Ordinary users cannot write C:\WINDOWS, so each test worker gets a workspace path.
                systemProperty("org.sqlite.tmpdir", sqliteNativeTmpDir.absolutePath)
            }

            project.tasks.withType(SqlDelightTask::class.java).configureEach {
                // SQLDelight 2.0.2 hard-codes processIsolation and supplies only its classpath.
                // Gradle 9.1 also clears the Windows worker environment, so TEMP/TMP and daemon
                // properties cannot reach this JVM. Preserve the plugin WorkAction and parameters,
                // adding only sqlite-jdbc's documented property. Remove this shim when SQLDelight
                // exposes worker fork options directly.
                actions.clear()
                actions.add(GenerateSqlDelightWithWritableSqliteTmp(sqliteNativeTmpDir.absolutePath))
            }
        }
    }
}

private class GenerateSqlDelightWithWritableSqliteTmp(
    private val sqliteNativeTmpDir: String,
) : Action<Task>, Serializable {
    override fun execute(task: Task) {
        val sqlDelightTask = task as SqlDelightTask
        val workerExecutor = sqlDelightTask.javaClass.methods
            .single { it.name == "getWorkerExecutor\$sqldelight_gradle_plugin" }
            .invoke(sqlDelightTask) as WorkerExecutor
        val queue = workerExecutor.processIsolation {
            classpath.from(sqlDelightTask.classpath)
            forkOptions.systemProperty("org.sqlite.tmpdir", sqliteNativeTmpDir)
        }
        queue.submit(SqlDelightTask.GenerateInterfaces::class.java) {
            outputDirectory.set(sqlDelightTask.outputDirectory)
            projectName.set(sqlDelightTask.projectName)
            properties.set(sqlDelightTask.properties)
            verifyMigrations.set(sqlDelightTask.verifyMigrations)
            compilationUnit.set(sqlDelightTask.compilationUnit)
        }
    }

    private companion object {
        const val serialVersionUID: Long = 1L
    }
}
