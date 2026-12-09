package app.fitsmate.core

import kotlin.test.Test
import kotlin.test.assertEquals

class LibraryTreeMosaicTest {
    private fun f(path: String) = RemoteEntry(path, false, 4_000_000, null)
    private fun set(path: String, target: String, vararg names: String) =
        Session(path, SessionKind.ASTRO, FolderInfo(target = target), names.map { f("$path/$it") })

    @Test
    fun mosaicFoldersListUnderTheirObject() {
        val plain = set("/Star/M 31/S50/2026-12-02/lights", "M 31", "Light_M 31_10.0s_IRCUT_20261202-200000.fit")
        val mosaic = set("/Star/Mosaic_M31/S50/2026-12-03/lights", "Mosaic_M31", "Light_Mosaic_M31_10.0s_IRCUT_20261203-200000.fit", "Light_Mosaic_M31_10.0s_IRCUT_20261203-200010.fit")
        val key = { s: Session -> s.title.uppercase().replace(Regex("[^A-Z0-9]"), "") }
        val scope = ScopeIdentity.Scope(ScopeIdentity.Kind.SEESTAR, "Seestar S50")
        val tree = LibraryTree.build(listOf(mosaic, plain), key) { scope }
        assertEquals(listOf("M 31"), tree.map { it.name })
        val names = tree.single().scopes.map { it.name }.toSet()
        assertEquals(2, names.size)
        assertEquals(1, names.count { it.endsWith(" mosaic") })
        // The mosaic's subs stay their own set, ready to stack on their own.
        assertEquals(2, tree.single().scopes.single { it.name.endsWith(" mosaic") }.subs)
    }
}
