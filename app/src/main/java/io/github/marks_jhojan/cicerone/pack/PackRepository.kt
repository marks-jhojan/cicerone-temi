package io.github.marks_jhojan.cicerone.pack

/**
 * Carga el paquete `core` y el paquete [packId] con un lector de archivos (en la app, los assets;
 * en las pruebas, un mapa). Nunca lanza: un archivo que no se puede leer cuenta como ausente y un
 * paquete inexistente devuelve [PackResult.Invalid] con el motivo.
 */
object PackRepository {
    const val ROOT = "packs"
    const val CORE_ID = "core"
    const val DEFAULT_ID = "museo-demo"

    /** [read] recibe una ruta como `packs/museo-demo/pack.json` y devuelve su texto, o null si no existe. */
    fun load(packId: String, read: (String) -> String?): PackResult {
        fun files(id: String) = PackParser.FILES
            .mapNotNull { name -> runCatching { read("$ROOT/$id/$name") }.getOrNull()?.let { name to it } }
            .toMap()
        val pack = files(packId)
        if (pack.isEmpty()) return PackResult.Invalid(listOf("No existe el paquete «$packId» en assets/$ROOT"))
        return PackParser.parse(pack, files(CORE_ID))
    }
}
