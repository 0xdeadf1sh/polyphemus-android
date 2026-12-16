import java.net.URI
import java.security.MessageDigest
import java.util.Base64

plugins {
    id("polyphemus.android.library")
    id("polyphemus.android.compose")
}

android {
    namespace = "com.polyphemus.feature.workspace"
}

/** The chart libraries, from npm by hash: Maven Central has no current copy of them. */
@CacheableTask
abstract class DrawLibraries : DefaultTask() {
    @get:Input abstract val packages: MapProperty<String, String>
    @get:Input abstract val files: MapProperty<String, String>
    @get:Internal abstract val downloads: DirectoryProperty
    @get:OutputDirectory abstract val out: DirectoryProperty
    @get:Inject abstract val archives: ArchiveOperations

    @TaskAction
    fun run() {
        val to = out.get().dir("draw").asFile.apply { deleteRecursively(); mkdirs() }
        packages.get().forEach { (name, sha512) ->
            val (id, version) = name.split("@")
            val tgz = downloads.get().file("$id-$version.tgz").asFile
            if (!tgz.isFile || hash(tgz.readBytes()) != sha512) {
                tgz.parentFile.mkdirs()
                val bytes = URI("https://registry.npmjs.org/$id/-/$id-$version.tgz").toURL().openStream().use { it.readBytes() }
                check(hash(bytes) == sha512) { "$name does not match its hash" }
                tgz.writeBytes(bytes)
            }
            val inside = archives.tarTree(archives.gzip(tgz)).matching { include("package/LICENSE", "package/${files.get().getValue(id)}") }
            inside.forEach { f ->
                if (f.name == "LICENSE") f.copyTo(to.resolve("$id.LICENSE.txt")) else to.resolve(f.name).writeText(global(id, f.readText()))
            }
        }
    }

    private fun hash(b: ByteArray) = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-512").digest(b))

    /** The interpreter ships only as a module, and a page from assets cannot import one. */
    private fun global(id: String, code: String): String {
        if (id != "vega-interpreter") return code
        val body = code.replace(Regex("(?m)^import \\{(.*)\\} from 'vega-util';"), "var {$1} = vega;")
            .replace("export { expression as expressionInterpreter };", "return { expressionInterpreter: expression };")
        check(!Regex("(?m)^(import|export) ").containsMatchIn(body)) { "$id has another shape" }
        return "var vegaInterpreter = (function () {\n$body\n})();\n"
    }
}

val drawLibraries = tasks.register<DrawLibraries>("drawLibraries") {
    packages.set(
        mapOf(
            "vega@6.4.3" to "FxtKA/Xc4WCwxvUiynrfNirPNwgc4idhpbO/VvlNHnznExIZlNw10dx/2CIikB9jX5QEbZr0mUOr10Y7T5L1fw==",
            "vega-lite@6.5.0" to "fMXF6s0MrIg0UTWnLIfeFtgSLzVhyzSKobzGrh5rhS+mL6FOYFG3m7ouJ4U23gj65EK+gl9FIIT5w7wLNaAzkA==",
            "vega-interpreter@2.3.3" to "0WqWQ6ozBXqkIR8QodM1PwOj7VFCF8qnzmYeXNRiX5bUNZKrhlV7BDocpe2HcA3z3g1CnGy7KnljGMFqQvJJRQ==",
            "mermaid@12.4.1" to "8uCLCSeow+N6CrNzAB54lbNFipC1DOPXZeOTeSlfvJaNUohg0A9eebmJNxs4Ik/OyEDqmF2thvyCzkwkmNnTtg==",
        ),
    )
    files.set(
        mapOf(
            "vega" to "build/vega.min.js",
            "vega-lite" to "build/vega-lite.min.js",
            "vega-interpreter" to "build/vega-interpreter.js",
            "mermaid" to "dist/mermaid.min.js",
        ),
    )
    downloads.set(gradle.gradleUserHomeDir.resolve("caches/polyphemus-npm"))
}

androidComponents.onVariants { v ->
    v.sources.assets?.addGeneratedSourceDirectory(drawLibraries, DrawLibraries::out)
}

dependencies {
    implementation(project(":agent"))
    implementation(project(":core:design"))
    implementation(project(":core:model"))

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.bundles.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.timber)

    testImplementation(libs.junit)
}
