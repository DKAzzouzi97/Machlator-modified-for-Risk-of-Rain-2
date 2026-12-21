package com.K1rAQu.Machlator

import java.util.Locale

/**
 * Numbers as the launcher's texts show them, in one place so that every screen says the same thing the same way.
 * No Android classes: only [tr] and the language.
 */

/**
 * A size for the player: "12.4 GB", "830 MB", "64 KB" (binary units, named as the phone's own screens name them).
 * Whole megabytes and kilobytes, one decimal for gigabytes.
 */
fun sizeText(bytes: Long): String {
    val b = bytes.coerceAtLeast(0)
    return when {
        b >= 1L shl 30 -> String.format(Locale.US, tr("%.1f GB", "%.1f ГБ", "%.1f ГБ", pt = "%.1f GB", es = "%.1f GB"), b / 1073741824.0)
        b >= 1L shl 20 -> tr("${b shr 20} MB", "${b shr 20} МБ", "${b shr 20} МБ", pt = "${b shr 20}MB", es = "${b shr 20} MB")
        else -> tr("${b shr 10} KB", "${b shr 10} КБ", "${b shr 10} КБ", pt = "${b shr 10} KB", es = "${b shr 10} KB")
    }
}

/** The form of a counted noun in Russian and Ukrainian: 1 файл, 2 файла, 5 файлов (11–14 take the last form). */
fun ruForm(n: Int, one: String, few: String, many: String): String {
    val m10 = Math.floorMod(n, 10)
    val m100 = Math.floorMod(n, 100)
    return when {
        m10 == 1 && m100 != 11 -> one
        m10 in 2..4 && m100 !in 12..14 -> few
        else -> many
    }
}

/**
 * "[n] [noun]" with the noun in the form the number asks for, in the interface language. Ukrainian counts like
 * Russian (one / few / many); without its forms the English ones show.
 */
fun countText(n: Int, enOne: String, enMany: String, ruOne: String, ruFew: String, ruMany: String,
              ukOne: String? = null, ukFew: String? = null, ukMany: String? = null,
              ptOne: String? = null, ptMany: String? = null, esOne: String? = null, esMany: String? = null): String = when {
    L10n.language == L10n.PT_BR && ptOne != null && ptMany != null -> "$n ${if (n == 1) ptOne else ptMany}"
    L10n.language == L10n.ES && esOne != null && esMany != null -> "$n ${if (n == 1) esOne else esMany}"
    L10n.russian -> "$n ${ruForm(n, ruOne, ruFew, ruMany)}"
    L10n.ukrainian && ukOne != null && ukFew != null && ukMany != null -> "$n ${ruForm(n, ukOne, ukFew, ukMany)}"
    else -> "$n ${if (n == 1) enOne else enMany}"
}

/** [n] files, in the interface language. */
fun filesText(n: Int): String = countText(n, "file", "files", "файл", "файла", "файлов", "файл", "файли", "файлів", "arquivo", "arquivos", "archivo", "archivos")

/** Localize the diagnostic templates stored in older library entries as English. */
fun localizedProblem(problem: String, ru: String = "", uk: String = ""): String {
    if (problem.isEmpty()) return problem
    if (L10n.russian && ru.isNotEmpty()) return ru
    if (L10n.ukrainian && uk.isNotEmpty()) return uk
    val pt = L10n.language == L10n.PT_BR
    if (!pt && L10n.language != L10n.ES) return problem
    fun between(before: String, after: String): String =
        problem.removePrefix(before).removeSuffix(after)
    return when {
        problem == "Info.plist names no executable (CFBundleExecutable)" ->
            if (pt) "O Info.plist não indica um executável (CFBundleExecutable)" else "Info.plist no indica un ejecutable (CFBundleExecutable)"
        problem.startsWith("the launch script ") && problem.endsWith(" could not be read") -> {
            val name = between("the launch script ", " could not be read")
            if (pt) "Não foi possível ler o script de inicialização $name" else "No se pudo leer el script de inicio $name"
        }
        problem.startsWith("the launch script ") && problem.endsWith(" starts no executable that could be found") -> {
            val name = between("the launch script ", " starts no executable that could be found")
            if (pt) "O script $name não inicia nenhum executável encontrado" else "El script $name no inicia ningún ejecutable que se pueda encontrar"
        }
        problem.startsWith("the launch script ") && problem.endsWith(", which is missing") -> {
            val parts = between("the launch script ", ", which is missing").split(" starts ", limit = 2)
            if (parts.size != 2) problem else if (pt) "O script ${parts[0]} inicia ${parts[1]}, que está ausente" else "El script ${parts[0]} inicia ${parts[1]}, que falta"
        }
        problem.startsWith("the executable Contents/MacOS/") && problem.endsWith(" is missing") -> {
            val name = between("the executable ", " is missing")
            if (pt) "O executável $name está ausente" else "Falta el ejecutable $name"
        }
        problem.endsWith(" is not a Mach-O executable") -> {
            val name = problem.removeSuffix(" is not a Mach-O executable")
            if (pt) "$name não é um executável Mach-O" else "$name no es un ejecutable Mach-O"
        }
        problem.startsWith("the executable") && problem.endsWith("an Apple Silicon (arm64) build is needed") -> {
            val desc = problem.removePrefix("the executable").substringBeforeLast(" is ")
            val arch = problem.substringAfterLast(" is ").substringBefore(" only:")
            if (pt) "O executável$desc é apenas $arch: é necessária uma versão Apple Silicon (arm64)"
            else "El ejecutable$desc es solo $arch: se necesita una versión Apple Silicon (arm64)"
        }
        else -> problem
    }
}
