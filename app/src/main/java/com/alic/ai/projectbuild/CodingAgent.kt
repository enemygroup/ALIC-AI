package com.alic.ai.projectbuild

import android.content.Context
import com.alic.ai.data.ApiConfig
import com.alic.ai.data.ChatMessage
import com.alic.ai.data.GeminiClient
import kotlinx.coroutines.flow.collect

/** Result of one coding job. [ok] is true only when every file really saved and validation passed. */
data class CodingReport(
    val project: String,
    val language: String,
    val folder: String,
    val saved: List<String>,
    val failed: List<String>,
    val issues: List<String>,
    val error: String?
) {
    val ok: Boolean get() = error == null && failed.isEmpty() && issues.isEmpty() && saved.isNotEmpty()
}

/**
 * Coding agent. Writes real files to Download/Alic Mobile/<Language folder>/<Project>/.
 * Nothing is reported as saved unless the write succeeded.
 */
object CodingAgent {
    private class Lang(val label: String, val folder: String, val hint: String, val web: Boolean = false)

    private val webWords = listOf("website", "web site", "webpage", "web page", "html", "css", "javascript", "landing page")
    private val makeWords = listOf("bana", "banao", "create", "make", "build", "likho", "bnao")

    private fun detect(text: String): Lang {
        val t = " " + text.lowercase() + " "
        return when {
            t.contains("flutter") -> Lang("Flutter (Dart)", "Flutter", "Flutter app: lib/main.dart and pubspec.yaml")
            t.contains("react") -> Lang("React", "React", "React app: package.json, src/App.jsx, src/index.jsx")
            t.contains("typescript") || t.contains(" ts ") -> Lang("TypeScript", "TypeScript", "TypeScript files, main file index.ts, plus tsconfig.json")
            t.contains("c++") || t.contains("cpp") -> Lang("C++", "C++", "C++ source: main.cpp, plus CMakeLists.txt or Makefile")
            t.contains("c#") || t.contains("csharp") -> Lang("C#", "CSharp", "C# console app: Program.cs and a .csproj file")
            t.contains("kotlin") -> Lang("Kotlin", "Kotlin", "Kotlin source files, main file Main.kt")
            t.contains("java ") -> Lang("Java", "Java", "Java source, main file Main.java")
            t.contains("php") -> Lang("PHP", "PHP", "PHP files, main file index.php")
            t.contains("sql") -> Lang("SQL", "SQL", "SQL scripts: schema.sql with tables and seed data")
            t.contains("python") -> Lang("Python", "Python", "Python 3 script(s), main file main.py, requirements.txt if needed")
            t.contains(" c language") || t.contains(" in c ") || t.contains(" c program") -> Lang("C", "C", "C source: main.c and a Makefile")
            else -> Lang("HTML, CSS, JavaScript", "HTML", "", web = true)
        }
    }

    /** Requests like "ek website banao" or "Python calculator bana do". Other chat stays normal. */
    fun isCodingRequest(text: String): Boolean {
        val t = text.lowercase()
        if (makeWords.none { t.contains(it) }) return false
        return webWords.any { t.contains(it) } || !detect(text).web
    }

    /** Project name from "naam X hoga", "named X", or a default. Only letters, digits and spaces. */
    fun projectName(text: String): String {
        val raw = Regex("(?i)naam\\s+(.+?)\\s+(hoga|hai|rakho|rakhna|ho)\\b").find(text)?.groupValues?.get(1)
            ?: Regex("(?i)(?:called|named)\\s+([A-Za-z0-9 ]{2,30})").find(text)?.groupValues?.get(1)
            ?: "Alic Project"
        return raw.replace(Regex("[^A-Za-z0-9 ]"), "").trim().take(40).ifBlank { "Alic Project" }
    }

    private fun mimeOf(path: String) = when {
        path.endsWith(".html") -> "text/html"
        path.endsWith(".css") -> "text/css"
        path.endsWith(".js") -> "application/javascript"
        path.endsWith(".json") -> "application/json"
        path.endsWith(".xml") -> "application/xml"
        else -> "text/plain"
    }

    private const val WEB_SYSTEM = """You are a senior web developer. Write a complete, working website.
Output ONLY the project files in this exact format, nothing else:
### FILE: index.html
```html
...full code...
```
### FILE: style.css
```css
...full code...
```
### FILE: script.js
```javascript
...full code...
```
Rules: index.html must link style.css and script.js. No explanations, no placeholder text."""

    private fun systemFor(l: Lang): String = if (l.web) WEB_SYSTEM else """You are a senior ${l.label} developer. Write a complete, working ${l.label} project for the request.
Output ONLY the project files in this exact format, nothing else:
### FILE: <relative path>
```<language>
...full code...
```
Rules: ${l.hint}. Put every file in the project folder. No explanations, no placeholder text."""

    /** Runs the whole job. [progress] receives real steps as they happen. Call from a background thread. */
    suspend fun build(
        ctx: Context,
        gemini: GeminiClient,
        cfg: ApiConfig,
        request: String,
        progress: (String) -> Unit
    ): CodingReport {
        val lang = detect(request)
        val project = projectName(request)
        val folderRel = "${lang.folder}/$project"
        val folderShown = "Download/Alic Mobile/$folderRel/"
        progress("Sir, requirements samajh gaya. Language: ${lang.label}. Project: $project.")

        val sb = StringBuilder()
        try {
            progress("Gemini se code aa raha hai...")
            gemini.stream(cfg, systemFor(lang), listOf(ChatMessage(role = "user", text = request))).collect { sb.append(it) }
        } catch (e: Exception) {
            return CodingReport(project, lang.label, folderShown, emptyList(), emptyList(), emptyList(),
                "Code generate nahi ho paya: ${e.message ?: "network error"}")
        }

        val files = ProjectParser.parse(sb.toString())
        if (files.isEmpty()) {
            return CodingReport(project, lang.label, folderShown, emptyList(), emptyList(), emptyList(),
                "Model ne project files nahi di. Dobara try karein.")
        }
        progress("${files.size} files mili. Ab save kar raha hoon.")

        val saved = mutableListOf<String>()
        val failed = mutableListOf<String>()
        for ((path, body) in files) {
            val n = ProjectSaver.write(ctx, "$folderRel/$path", body.toByteArray(Charsets.UTF_8), mimeOf(path))
            if (n >= 0) { saved += path; progress("✓ $path saved") }
            else { failed += path; progress("✗ $path save nahi hui") }
        }

        progress("Files validate kar raha hoon...")
        val issues = mutableListOf<String>()
        files.filter { it.second.isBlank() }.forEach { issues += "${it.first} khaali hai" }
        if (lang.web) {
            val byName = files.associate { it.first to it.second }
            val html = byName["index.html"]
            if (html == null) issues += "index.html nahi bani"
            else {
                if (!html.contains("<html", ignoreCase = true) && !html.contains("<!doctype", ignoreCase = true))
                    issues += "index.html mein HTML structure nahi hai"
                if (html.contains("style.css") && "style.css" !in byName) issues += "style.css link hai par file nahi"
                if (html.contains("script.js") && "script.js" !in byName) issues += "script.js link hai par file nahi"
            }
        }
        return CodingReport(project, lang.label, folderShown, saved, failed, issues, null)
    }

    /** Message shown in chat. Success text only when the report is really ok. */
    fun summary(r: CodingReport): String {
        if (r.error != null) return "Sir, project complete nahi ho paya.\nProblem: ${r.error}\nDobara bolein to main phir se try karunga."
        if (!r.ok) {
            val parts = mutableListOf<String>()
            if (r.failed.isNotEmpty()) parts += "Save nahi hui: " + r.failed.joinToString(", ")
            if (r.issues.isNotEmpty()) parts += "Validation: " + r.issues.joinToString("; ")
            return "Sir, project poori tarah save nahi hua.\n" + parts.joinToString("\n") +
                "\nJo files save huin, woh wahin hain: ${r.folder}"
        }
        return "Sir, aapka project successfully complete ho chuka hai!\n\n" +
            "Project Name: ${r.project}\nLanguage: ${r.language}\nTotal Files: ${r.saved.size}\nStatus: Successfully Saved\n\n" +
            "Location:\n${r.folder}\n\nSir, aapka project ready hai."
    }
}
