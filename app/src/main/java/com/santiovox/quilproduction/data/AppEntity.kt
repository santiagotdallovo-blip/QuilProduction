package com.santiovox.quilproduction.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission

/**
 * Um app (SFWA) instalado no Quil.
 *
 * [id] é interno e aleatório (vira o host virtual `<id>.invalid`). O id do manifesto fica em
 * [manifestId] e só serve para reconhecer atualizações: NUNCA é usado para isolar dados, porque
 * qualquer arquivo pode declarar o id de outro app.
 */
@Entity(tableName = "apps", indices = [Index("manifestId")])
data class AppEntity(
    @PrimaryKey val id: String,
    val manifestId: String,
    val name: String,
    val version: String,
    val description: String,
    val hasManifest: Boolean,
    val hasIcon: Boolean,
    val declaredPermissions: Set<String>,
    val grantedPermissions: Set<String>,
    val sha256: String,
    val sizeBytes: Long,
    /** O HTML é UTF-8 válido? Se não for, deixamos o `<meta charset>` decidir. */
    val utf8: Boolean,
    val installedAt: Long,
    val updatedAt: Long,
    val lastOpenedAt: Long?,
    /** Tamanho do card na grade: ver [TileSize]. */
    @ColumnInfo(defaultValue = "0") val tileSize: Int = 0,
    /** Posição na grade (menor = primeiro). Valores únicos. */
    @ColumnInfo(defaultValue = "0") val sortOrder: Int = 0,
    /** Quando a prévia (thumb.jpg) foi gerada; 0 = não existe. Serve também para atualizar a imagem na tela. */
    @ColumnInfo(defaultValue = "0") val thumbAt: Long = 0,
    /** Permissões que o usuário NEGOU de forma permanente. As que não estão aqui nem em [grantedPermissions] são perguntadas ao usar. */
    @ColumnInfo(defaultValue = "''") val deniedPermissions: Set<String> = emptySet(),
    /** 0 = arquivo único (.html); 1 = pacote (.quil / .zip com vários arquivos). */
    @ColumnInfo(defaultValue = "0") val kind: Int = 0,
    /** Arquivo de entrada dentro de www/ (normalmente index.html). */
    @ColumnInfo(defaultValue = "'index.html'") val entry: String = "index.html",
    /** Impressão digital da chave que assinou o pacote; vazio = sem assinatura. */
    @ColumnInfo(defaultValue = "''") val signer: String = "",
    /** Texto do campo developer do manifesto (informativo). */
    @ColumnInfo(defaultValue = "''") val developer: String = "",
    /** Runtimes embutidos que o app declarou (pyodide, typescript...). */
    @ColumnInfo(defaultValue = "''") val runtimes: Set<String> = emptySet(),
    /** Dependências declaradas, uma por linha: "nome versão · licença" (só para mostrar ao usuário). */
    @ColumnInfo(defaultValue = "''") val dependencies: Set<String> = emptySet(),
    /** Criação declarada pelo autor no manifesto (`created`), ms UTC; 0 = desconhecida. Ver [AppDates]. Nunca é inventada. */
    @ColumnInfo(defaultValue = "0") val declaredCreatedAt: Long = 0,
    /** `display` do manifesto ("standard" ou "immersive"); vazio = não declarado. Ver [com.santiovox.quilproduction.window.WindowPolicy]. */
    @ColumnInfo(defaultValue = "''") val declaredDisplay: String = "",
    /** `zoom` do manifesto ("fixed" ou "page"); vazio = não declarado. */
    @ColumnInfo(defaultValue = "''") val declaredZoom: String = "",
    /** Site antigo (`legacy: true` no manifesto, ou página sem manifesto com marcas de época): APIs retiradas e largura de computador. */
    @ColumnInfo(defaultValue = "0") val legacy: Boolean = false,
    /** `threads: true` no manifesto: SharedArrayBuffer e WebAssembly com vários núcleos. Ver [com.santiovox.quilproduction.runtime.WebThreads]. */
    @ColumnInfo(defaultValue = "0") val threads: Boolean = false,
    /** `shortcuts` e `share` do manifesto, em JSON; vazio = nenhum. Ver [com.santiovox.quilproduction.manifest.AppIntegration]. */
    @ColumnInfo(defaultValue = "''") val integration: String = "",
) {
    /** Permitida SEMPRE (não considera "permitir desta vez": quem sabe isso é o [com.santiovox.quilproduction.runtime.PermissionGate]). */
    fun can(p: QuilPermission): Boolean = p.id in grantedPermissions
    fun stateOf(p: QuilPermission): PermState = when {
        p.id in grantedPermissions -> PermState.ALLOW
        p.id in deniedPermissions -> PermState.DENY
        else -> PermState.ASK
    }
    val tile: TileSize get() = TileSize.fromInt(tileSize)
    val isBundle: Boolean get() = kind == 1
    val links: com.santiovox.quilproduction.manifest.AppIntegration get() = com.santiovox.quilproduction.manifest.AppIntegration.of(integration)
}

/** Cards da grade interna do Quil ("widgets"): pequeno (1 coluna), largo (2 colunas) e grande (2 colunas com prévia). */
enum class TileSize(val value: Int, val label: String, val span: Int) {
    SMALL(0, "Pequeno", 1),
    WIDE(1, "Largo", 2),
    LARGE(2, "Grande", 2);

    fun next(): TileSize = entries[(ordinal + 1) % entries.size]

    companion object {
        fun fromInt(v: Int): TileSize = entries.firstOrNull { it.value == v } ?: SMALL
    }
}

class Converters {
    @TypeConverter
    fun fromSet(value: Set<String>): String = value.joinToString("\n")

    @TypeConverter
    fun toSet(value: String): Set<String> = if (value.isEmpty()) emptySet() else value.split('\n').toSet()
}
