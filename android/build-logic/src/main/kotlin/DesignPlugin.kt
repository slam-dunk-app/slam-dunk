import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.api.DefaultTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.TaskAction
import org.w3c.dom.Element

/**
 * The repository's design/ directory, read at build time. Nothing generated is committed: the
 * Kotlin tokens, the icons and the shaders are produced into build/ on every build that needs them.
 */
private fun Project.designDir(): File = rootDir.resolve("../design").canonicalFile

/** For the pure-Kotlin core module: generates Tokens.kt from design/tokens.json. */
class DesignTokensPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val task = project.tasks.register("generateTokens", GenerateTokens::class.java) {
            tokens.set(project.designDir().resolve("tokens.json"))
            outputDir.set(project.layout.buildDirectory.dir("generated/tokens"))
        }
        project.plugins.withId("org.jetbrains.kotlin.jvm") {
            project.extensions.getByType(SourceSetContainer::class.java).getByName("main").java.srcDir(task.flatMap { it.outputDir })
        }
    }
}

/** For the app: generates the icons as Kotlin path data and copies the shaders (and scenes) into assets. */
class DesignAndroidPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val design = project.designDir()
        val icons = project.tasks.register("generateIcons", GenerateIcons::class.java) {
            iconDir.set(design.resolve("icons"))
            outputDir.set(project.layout.buildDirectory.dir("generated/icons"))
        }
        val shaders = project.tasks.register("copyShaders", CopyAssets::class.java) {
            source.set(design.resolve("src/render/gl"))
            fileExtensions.set(listOf("glsl"))
            subdirectory.set("shaders")
            outputDir.set(project.layout.buildDirectory.dir("generated/assets/shaders"))
        }
        // The photos standing in for the camera in scenario mode, and the scenarios (debug builds).
        val scenes = project.tasks.register("copyScenes", CopyAssets::class.java) {
            source.set(design)
            fileExtensions.set(listOf("jpg", "json"))
            include.set(listOf("scenes/bright.jpg", "scenes/dark.jpg", "scenarios.json"))
            subdirectory.set("design")
            outputDir.set(project.layout.buildDirectory.dir("generated/assets/scenes"))
        }
        project.plugins.withId("com.android.application") {
            val components = project.extensions.getByType(ApplicationAndroidComponentsExtension::class.java)
            components.onVariants { variant ->
                variant.sources.kotlin?.addGeneratedSourceDirectory(icons, GenerateIcons::outputDir)
                variant.sources.assets?.addGeneratedSourceDirectory(shaders, CopyAssets::outputDir)
                if (variant.buildType == "debug") variant.sources.assets?.addGeneratedSourceDirectory(scenes, CopyAssets::outputDir)
            }
        }
    }
}

@CacheableTask
abstract class GenerateTokens : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val tokens: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val parsed = DesignTokens(tokens.get().asFile)
        val out = StringBuilder()
        out.appendLine("// Generated from design/tokens.json at build time. Do not edit.")
        out.appendLine("@file:Suppress(\"ClassName\", \"ObjectPropertyName\", \"unused\")")
        out.appendLine()
        out.appendLine("package io.github.slam_dunk_app.core.tokens")
        out.appendLine()
        out.appendLine("/** The design tokens, as named constants. Lengths in dp, durations in ms. */")
        out.appendLine("object Tokens {")

        // Group tokens into a tree of objects following their paths.
        class Node(val children: LinkedHashMap<String, Node> = LinkedHashMap(), var token: DesignTokens.Token? = null)
        val root = Node()
        for (t in parsed.tokens) {
            var n = root
            val parts = t.path.split('.')
            for (p in parts.dropLast(1)) n = n.children.getOrPut(p) { Node() }
            n.children.getOrPut(parts.last()) { Node() }.token = t
        }
        fun emit(node: Node, indent: String) {
            for ((name, child) in node.children) {
                val t = child.token
                if (t != null) {
                    t.description?.let { out.appendLine("$indent/** ${it.replace("*/", "* /")} */") }
                    out.appendLine("${indent}val $name: ${kotlinType(t.type)} = ${kotlinValue(t.value)}")
                } else {
                    out.appendLine("${indent}object $name {")
                    emit(child, "$indent    ")
                    out.appendLine("$indent}")
                }
            }
        }
        emit(root, "    ")
        out.appendLine()
        out.appendLine("    /** Every token in canonical form, keyed by path, for the conformance test. */")
        out.appendLine("    val canonical: Map<String, Any> by lazy {")
        out.appendLine("        linkedMapOf(")
        for (t in parsed.tokens) out.appendLine("            \"${t.path}\" to ${canonicalValue(t.value)},")
        out.appendLine("        )")
        out.appendLine("    }")
        out.appendLine("}")
        val dir = outputDir.get().asFile.resolve("io/github/slam_dunk_app/core/tokens")
        dir.deleteRecursively()
        dir.mkdirs()
        dir.resolve("Tokens.kt").writeText(out.toString())
    }

    private fun kotlinType(type: String) = when (type) {
        "color" -> "Rgba"
        "dimension", "duration", "number", "fontWeight" -> "Double"
        "fontFamily" -> "String"
        "cubicBezier" -> "Bezier"
        "transition" -> "Transition"
        "shadow" -> "Shadow"
        "typography" -> "Typography"
        else -> error(type)
    }

    private fun num(d: Double) = d.toString()

    private fun kotlinValue(v: DesignTokens.Value): String = when (v) {
        is DesignTokens.Color -> "Rgba(0x${v.hex.drop(1)}L)"
        is DesignTokens.Number -> num(v.value)
        is DesignTokens.Text -> "\"${v.value}\""
        is DesignTokens.Bezier -> "Bezier(${v.values.joinToString { num(it) }})"
        is DesignTokens.Composite -> when (v.type) {
            "transition" -> "Transition(${kotlinValue(v.fields.getValue("duration"))}, ${kotlinValue(v.fields.getValue("delay"))}, ${kotlinValue(v.fields.getValue("timingFunction"))})"
            "shadow" -> "Shadow(${listOf("color", "offsetX", "offsetY", "blur", "spread").joinToString { kotlinValue(v.fields.getValue(it)) }})"
            "typography" -> "Typography(${listOf("fontFamily", "fontSize", "fontWeight", "letterSpacing", "lineHeight").joinToString { kotlinValue(v.fields.getValue(it)) }})"
            else -> error(v.type)
        }
    }

    private fun canonicalValue(v: DesignTokens.Value): String = when (v) {
        is DesignTokens.Color -> "\"${v.hex}\""
        is DesignTokens.Number -> num(v.value)
        is DesignTokens.Text -> "\"${v.value}\""
        is DesignTokens.Bezier -> "listOf(${v.values.joinToString { num(it) }})"
        is DesignTokens.Composite -> "linkedMapOf(${v.fields.entries.joinToString { (k, f) -> "\"$k\" to ${canonicalValue(f)}" }})"
    }
}

/**
 * Turns the SVG icons into Kotlin path data, so the app draws them with the stroke width each
 * place asks for (as the mock does), not one baked into a vector drawable.
 */
@CacheableTask
abstract class GenerateIcons : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val iconDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val files = iconDir.get().asFile.listFiles { f -> f.extension == "svg" }!!.sortedBy { it.name }
        val out = StringBuilder()
        out.appendLine("// Generated from design/icons/*.svg at build time. Do not edit.")
        out.appendLine("package io.github.slam_dunk_app.slamdunk.ui")
        out.appendLine()
        out.appendLine("/** The design's icons: 24-unit outline paths, drawn with round caps and joins. */")
        out.appendLine("enum class Icon(val paths: List<String>) {")
        for (f in files) {
            val name = f.nameWithoutExtension.uppercase().replace('-', '_')
            val paths = svgPaths(f)
            out.appendLine("    $name(listOf(${paths.joinToString { "\"$it\"" }})),")
        }
        out.appendLine("}")
        val dir = outputDir.get().asFile.resolve("io/github/slam_dunk_app/slamdunk/ui")
        dir.deleteRecursively()
        dir.mkdirs()
        dir.resolve("Icons.kt").writeText(out.toString())
    }

    private fun svgPaths(file: File): List<String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val svg = doc.documentElement
        require(svg.getAttribute("viewBox") == "0 0 24 24") { "${file.name}: viewBox must be 0 0 24 24" }
        val paths = ArrayList<String>()
        val nodes = svg.childNodes
        for (i in 0 until nodes.length) {
            val e = nodes.item(i) as? Element ?: continue
            fun a(n: String) = e.getAttribute(n).ifEmpty { "0" }.toDouble()
            fun f(d: Double) = if (d == Math.rint(d)) d.toLong().toString() else d.toString()
            paths += when (e.tagName) {
                "path" -> e.getAttribute("d")
                "circle" -> {
                    val cx = a("cx")
                    val cy = a("cy")
                    val r = a("r")
                    "M${f(cx - r)} ${f(cy)}a${f(r)} ${f(r)} 0 1 0 ${f(2 * r)} 0a${f(r)} ${f(r)} 0 1 0 ${f(-2 * r)} 0z"
                }
                "line" -> "M${f(a("x1"))} ${f(a("y1"))}L${f(a("x2"))} ${f(a("y2"))}"
                "rect" -> {
                    val x = a("x")
                    val y = a("y")
                    val w = a("width")
                    val h = a("height")
                    val r = if (e.hasAttribute("rx")) a("rx") else if (e.hasAttribute("ry")) a("ry") else 0.0
                    if (r == 0.0) {
                        "M${f(x)} ${f(y)}h${f(w)}v${f(h)}h${f(-w)}z"
                    } else {
                        "M${f(x + r)} ${f(y)}h${f(w - 2 * r)}a${f(r)} ${f(r)} 0 0 1 ${f(r)} ${f(r)}v${f(h - 2 * r)}a${f(r)} ${f(r)} 0 0 1 ${f(-r)} ${f(r)}h${f(-(w - 2 * r))}a${f(r)} ${f(r)} 0 0 1 ${f(-r)} ${f(-r)}v${f(-(h - 2 * r))}a${f(r)} ${f(r)} 0 0 1 ${f(r)} ${f(-r)}z"
                    }
                }
                "polyline", "polygon" -> {
                    val pts = e.getAttribute("points").trim().split(Regex("[\\s,]+")).chunked(2)
                    "M" + pts.joinToString("L") { "${it[0]} ${it[1]}" } + if (e.tagName == "polygon") "z" else ""
                }
                else -> error("${file.name}: unsupported element <${e.tagName}>")
            }
        }
        return paths
    }
}

/** Copies files from the design directory into an assets directory, under [subdirectory]. */
@CacheableTask
abstract class CopyAssets : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val source: DirectoryProperty

    /** File extensions to copy from the top of [source], unless [include] lists paths. */
    @get:Input
    abstract val fileExtensions: ListProperty<String>

    @get:Input
    abstract val include: ListProperty<String>

    @get:Input
    abstract val subdirectory: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    init {
        include.convention(emptyList())
    }

    @TaskAction
    fun copy() {
        val root = source.get().asFile
        val out = outputDir.get().asFile
        out.deleteRecursively()
        val target = out.resolve(subdirectory.get()).apply { mkdirs() }
        val files = if (include.get().isNotEmpty()) {
            include.get().map { root.resolve(it) }
        } else {
            root.listFiles { f -> f.extension in fileExtensions.get() }!!.toList()
        }
        for (f in files) {
            require(f.isFile) { "missing design file $f" }
            f.copyTo(target.resolve(f.name), overwrite = true)
        }
    }
}
