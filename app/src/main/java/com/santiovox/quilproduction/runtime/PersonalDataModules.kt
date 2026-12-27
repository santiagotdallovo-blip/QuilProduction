package com.santiovox.quilproduction.runtime

import android.Manifest
import android.app.Activity
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.provider.CalendarContract
import android.provider.ContactsContract
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.TimeZone

private suspend fun androidPermission(ctx: BridgeContext, vararg perms: String) {
    val host = ctx.services.host
    if (!host.requestPermissions(perms.toList(), true)) {
        host.notifyBlocked("O Android negou o acesso. Libere em Configurações.", offerSettings = true)
        throw BridgeException("android_permission_denied", "Permissão negada no Android")
    }
}

private fun Cursor.str(i: Int): String = if (isNull(i)) "" else getString(i)

/** `Quil.contacts`: ler, escolher e criar contatos. O seletor do Android não dá acesso à agenda inteira. */
object ContactsModule {
    private const val MAX = 2000

    private fun search(ctx: BridgeContext, query: String, limit: Int, offset: Int): JSONObject {
        val resolver = ctx.services.context.contentResolver
        val base = if (query.isBlank()) ContactsContract.Contacts.CONTENT_URI
        else Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_FILTER_URI, Uri.encode(query))
        val byId = LinkedHashMap<Long, JSONObject>()
        var total = 0
        resolver.query(base, arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME_PRIMARY, ContactsContract.Contacts.LOOKUP_KEY), null, null,
            ContactsContract.Contacts.DISPLAY_NAME_PRIMARY + " COLLATE NOCASE ASC")?.use { c ->
            total = c.count
            if (offset > 0 && !c.moveToPosition(offset - 1)) return@use
            while (byId.size < limit && c.moveToNext()) {
                val id = c.getLong(0)
                byId[id] = JSONObject().put("id", id.toString()).put("name", c.str(1)).put("lookupKey", c.str(2))
                    .put("phones", JSONArray()).put("emails", JSONArray())
            }
        }
        if (byId.isNotEmpty()) {
            val ids = byId.keys.joinToString(",")
            resolver.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(ContactsContract.Data.CONTACT_ID, ContactsContract.Data.MIMETYPE, ContactsContract.Data.DATA1),
                "${ContactsContract.Data.CONTACT_ID} IN ($ids) AND ${ContactsContract.Data.MIMETYPE} IN (?,?)",
                arrayOf(ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE, ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE),
                null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val contact = byId[c.getLong(0)] ?: continue
                    val list = contact.getJSONArray(if (c.str(1) == ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE) "phones" else "emails")
                    val v = c.str(2)
                    if (v.isNotEmpty() && (0 until list.length()).none { list.getString(it) == v }) list.put(v)
                }
            }
        }
        return JSONObject().put("contacts", JSONArray(byId.values.toList())).put("total", total)
    }

    private fun add(ctx: BridgeContext, p: JSONObject): String {
        val name = p.optString("name", "").take(200)
        if (name.isBlank()) throw BridgeException("bad_args", "Informe name")
        val ops = ArrayList<ContentProviderOperation>()
        ops += ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
            .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null).withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null).build()
        fun data(mime: String, values: Map<String, Any>) {
            val b = ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0).withValue(ContactsContract.Data.MIMETYPE, mime)
            values.forEach { (k, v) -> b.withValue(k, v) }
            ops += b.build()
        }
        data(ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE, mapOf(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME to name))
        fun list(key: String): List<String> = p.optJSONArray(key)?.let { a -> (0 until minOf(a.length(), 10)).map { a.optString(it).take(200) } }
            ?: listOf(p.optString(key.removeSuffix("s"), "").take(200))
        list("phones").filter { it.isNotBlank() }.forEach {
            data(ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE, mapOf(ContactsContract.CommonDataKinds.Phone.NUMBER to it, ContactsContract.CommonDataKinds.Phone.TYPE to ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE))
        }
        list("emails").filter { it.isNotBlank() }.forEach {
            data(ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE, mapOf(ContactsContract.CommonDataKinds.Email.ADDRESS to it, ContactsContract.CommonDataKinds.Email.TYPE to ContactsContract.CommonDataKinds.Email.TYPE_HOME))
        }
        p.optString("note", "").take(2000).takeIf { it.isNotBlank() }?.let {
            data(ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE, mapOf(ContactsContract.CommonDataKinds.Note.NOTE to it))
        }
        val results = ctx.services.context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
        return results.firstOrNull()?.uri?.let { ContentUris.parseId(it).toString() } ?: ""
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["contacts.list"] = BridgeMethod(QuilPermission.CONTACTS_READ) { ctx, p ->
            androidPermission(ctx, Manifest.permission.READ_CONTACTS)
            val limit = p.optInt("limit", 500).coerceIn(1, MAX)
            val offset = p.optInt("offset", 0).coerceAtLeast(0)
            ctx.audit("contacts", "list")
            withContext(Dispatchers.IO) { search(ctx, p.optString("query", ""), limit, offset) }
        }

        // Seletor do Android: o usuário escolhe UM item; não precisa da permissão do Android.
        m["contacts.pick"] = BridgeMethod(QuilPermission.CONTACTS_READ) { ctx, p ->
            val type = p.optString("type", "phone")
            val uri = if (type == "email") ContactsContract.CommonDataKinds.Email.CONTENT_URI else ContactsContract.CommonDataKinds.Phone.CONTENT_URI
            val r = ctx.services.host.startForResult(Intent(Intent.ACTION_PICK, uri))
            val picked = r.data?.data
            if (r.resultCode != Activity.RESULT_OK || picked == null) throw BridgeException("cancelled", "Cancelado pelo usuário")
            withContext(Dispatchers.IO) {
                val out = JSONObject()
                ctx.services.context.contentResolver.query(
                    picked, arrayOf(ContactsContract.Contacts.DISPLAY_NAME, ContactsContract.Data.DATA1), null, null, null,
                )?.use { c ->
                    if (c.moveToFirst()) {
                        out.put("name", c.str(0)).put(if (type == "email") "email" else "phone", c.str(1))
                    }
                }
                out
            }
        }

        m["contacts.add"] = BridgeMethod(QuilPermission.CONTACTS_WRITE) { ctx, p ->
            androidPermission(ctx, Manifest.permission.WRITE_CONTACTS, Manifest.permission.READ_CONTACTS)
            val id = withContext(Dispatchers.IO) { add(ctx, p) }
            ctx.audit("contacts", "add")
            JSONObject().put("rawContactId", id)
        }

        // Abre o app de contatos com os campos preenchidos: quem salva é o usuário.
        m["contacts.openEditor"] = BridgeMethod(QuilPermission.CONTACTS_WRITE) { ctx, p ->
            val i = Intent(Intent.ACTION_INSERT, ContactsContract.Contacts.CONTENT_URI)
            p.optString("name", "").takeIf { it.isNotBlank() }?.let { i.putExtra(ContactsContract.Intents.Insert.NAME, it) }
            p.optString("phone", "").takeIf { it.isNotBlank() }?.let { i.putExtra(ContactsContract.Intents.Insert.PHONE, it) }
            p.optString("email", "").takeIf { it.isNotBlank() }?.let { i.putExtra(ContactsContract.Intents.Insert.EMAIL, it) }
            i.putExtra("finishActivityOnSaveCompleted", true)
            val r = ctx.services.host.startForResult(i)
            JSONObject().put("saved", r.resultCode == Activity.RESULT_OK)
        }
    }
}

/** `Quil.calendar`: calendários e compromissos do aparelho (CalendarContract). */
object CalendarModule {
    private fun calendars(ctx: BridgeContext): JSONArray {
        val arr = JSONArray()
        ctx.services.context.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            arrayOf(
                CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, CalendarContract.Calendars.ACCOUNT_NAME,
                CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.Calendars.CALENDAR_COLOR, CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
                CalendarContract.Calendars.IS_PRIMARY,
            ),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                arr.put(
                    JSONObject().put("id", c.getLong(0).toString()).put("name", c.str(1)).put("account", c.str(2)).put("accountType", c.str(3))
                        .put("color", "#%06X".format(c.getInt(4) and 0xFFFFFF))
                        .put("writable", c.getInt(5) >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR)
                        .put("primary", c.getInt(6) == 1),
                )
            }
        }
        return arr
    }

    private fun events(ctx: BridgeContext, from: Long, to: Long, calendarId: String, limit: Int): JSONArray {
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also { ContentUris.appendId(it, from); ContentUris.appendId(it, to) }.build()
        val arr = JSONArray()
        val where = if (calendarId.isNotEmpty()) "${CalendarContract.Instances.CALENDAR_ID} = ?" else null
        ctx.services.context.contentResolver.query(
            uri,
            arrayOf(
                CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
                CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION, CalendarContract.Instances.DESCRIPTION,
                CalendarContract.Instances.CALENDAR_ID,
            ),
            where, if (where != null) arrayOf(calendarId) else null, CalendarContract.Instances.BEGIN + " ASC",
        )?.use { c ->
            while (c.moveToNext() && arr.length() < limit) {
                arr.put(
                    JSONObject().put("id", c.getLong(0).toString()).put("title", c.str(1)).put("start", c.getLong(2)).put("end", c.getLong(3))
                        .put("allDay", c.getInt(4) == 1).put("location", c.str(5)).put("description", c.str(6)).put("calendarId", c.getLong(7).toString()),
                )
            }
        }
        return arr
    }

    private fun writableCalendar(ctx: BridgeContext, wanted: String): String {
        val list = calendars(ctx)
        val all = (0 until list.length()).map { list.getJSONObject(it) }.filter { it.optBoolean("writable") }
        if (wanted.isNotEmpty()) return all.firstOrNull { it.getString("id") == wanted }?.getString("id")
            ?: throw BridgeException("not_found", "Calendário inexistente ou somente leitura")
        return (all.firstOrNull { it.optBoolean("primary") } ?: all.firstOrNull())?.getString("id")
            ?: throw BridgeException("no_calendar", "Nenhum calendário gravável no aparelho (crie um com Quil.calendar.createCalendar)")
    }

    private fun values(p: JSONObject, creating: Boolean): ContentValues {
        val v = ContentValues()
        if (p.has("title")) v.put(CalendarContract.Events.TITLE, p.optString("title").take(500))
        if (p.has("description")) v.put(CalendarContract.Events.DESCRIPTION, p.optString("description").take(8000))
        if (p.has("location")) v.put(CalendarContract.Events.EVENT_LOCATION, p.optString("location").take(500))
        val allDay = p.optBoolean("allDay", false)
        if (p.has("allDay") || creating) v.put(CalendarContract.Events.ALL_DAY, if (allDay) 1 else 0)
        if (creating && (!p.has("start") || !p.has("title"))) throw BridgeException("bad_args", "Informe title e start (ms)")
        if (p.has("start")) v.put(CalendarContract.Events.DTSTART, p.getLong("start"))
        val rrule = p.optString("rrule", "").take(500)
        if (creating) {
            val start = p.getLong("start")
            val end = p.optLong("end", start + 3_600_000)
            if (end < start) throw BridgeException("bad_args", "end antes de start")
            if (rrule.isNotEmpty()) {
                v.put(CalendarContract.Events.RRULE, rrule)
                v.put(CalendarContract.Events.DURATION, "P${(end - start) / 1000}S")
            } else v.put(CalendarContract.Events.DTEND, end)
            v.put(CalendarContract.Events.EVENT_TIMEZONE, if (allDay) "UTC" else TimeZone.getDefault().id)
        } else if (p.has("end")) v.put(CalendarContract.Events.DTEND, p.getLong("end"))
        return v
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["calendar.list"] = BridgeMethod(QuilPermission.CALENDAR_READ) { ctx, _ ->
            androidPermission(ctx, Manifest.permission.READ_CALENDAR)
            withContext(Dispatchers.IO) { JSONObject().put("calendars", calendars(ctx)) }
        }
        m["calendar.events"] = BridgeMethod(QuilPermission.CALENDAR_READ) { ctx, p ->
            androidPermission(ctx, Manifest.permission.READ_CALENDAR)
            val from = p.optLong("from", System.currentTimeMillis() - 86_400_000L)
            val to = p.optLong("to", from + 31L * 86_400_000L)
            if (to < from || to - from > 5L * 366 * 86_400_000L) throw BridgeException("bad_args", "Intervalo inválido (máx. 5 anos)")
            ctx.audit("calendar", "events")
            withContext(Dispatchers.IO) { JSONObject().put("events", events(ctx, from, to, p.optString("calendarId", ""), p.optInt("limit", 1000).coerceIn(1, 5000))) }
        }
        // Calendário local (sem conta), útil em aparelhos sem conta sincronizada.
        m["calendar.createCalendar"] = BridgeMethod(QuilPermission.CALENDAR_WRITE) { ctx, p ->
            androidPermission(ctx, Manifest.permission.WRITE_CALENDAR, Manifest.permission.READ_CALENDAR)
            val name = p.optString("name", "").take(100).ifBlank { ctx.app.name }
            withContext(Dispatchers.IO) {
                val account = "Quil"
                val v = ContentValues().apply {
                    put(CalendarContract.Calendars.ACCOUNT_NAME, account)
                    put(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
                    put(CalendarContract.Calendars.NAME, name)
                    put(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, name)
                    put(CalendarContract.Calendars.CALENDAR_COLOR, 0xFF8C7BFF.toInt())
                    put(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.CAL_ACCESS_OWNER)
                    put(CalendarContract.Calendars.OWNER_ACCOUNT, account)
                    put(CalendarContract.Calendars.CALENDAR_TIME_ZONE, TimeZone.getDefault().id)
                    put(CalendarContract.Calendars.VISIBLE, 1)
                    put(CalendarContract.Calendars.SYNC_EVENTS, 1)
                }
                val uri = CalendarContract.Calendars.CONTENT_URI.buildUpon()
                    .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
                    .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, account)
                    .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL).build()
                val inserted = ctx.services.context.contentResolver.insert(uri, v) ?: throw BridgeException("io_error", "O Android não criou o calendário")
                JSONObject().put("id", ContentUris.parseId(inserted).toString())
            }
        }
        m["calendar.create"] = BridgeMethod(QuilPermission.CALENDAR_WRITE) { ctx, p ->
            androidPermission(ctx, Manifest.permission.WRITE_CALENDAR, Manifest.permission.READ_CALENDAR)
            withContext(Dispatchers.IO) {
                val v = values(p, creating = true)
                v.put(CalendarContract.Events.CALENDAR_ID, writableCalendar(ctx, p.optString("calendarId", "")).toLong())
                val resolver = ctx.services.context.contentResolver
                val uri = resolver.insert(CalendarContract.Events.CONTENT_URI, v) ?: throw BridgeException("io_error", "Não foi possível criar")
                val id = ContentUris.parseId(uri)
                if (p.has("reminderMinutes")) {
                    resolver.insert(
                        CalendarContract.Reminders.CONTENT_URI,
                        ContentValues().apply {
                            put(CalendarContract.Reminders.EVENT_ID, id)
                            put(CalendarContract.Reminders.MINUTES, p.optInt("reminderMinutes", 10).coerceIn(0, 40_320))
                            put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
                        },
                    )
                }
                ctx.audit("calendar", "create")
                JSONObject().put("id", id.toString())
            }
        }
        m["calendar.update"] = BridgeMethod(QuilPermission.CALENDAR_WRITE) { ctx, p ->
            androidPermission(ctx, Manifest.permission.WRITE_CALENDAR, Manifest.permission.READ_CALENDAR)
            val id = p.optString("id", "").toLongOrNull() ?: throw BridgeException("bad_args", "id inválido")
            withContext(Dispatchers.IO) {
                val n = ctx.services.context.contentResolver.update(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id), values(p, creating = false), null, null)
                ctx.audit("calendar", "update")
                JSONObject().put("updated", n)
            }
        }
        m["calendar.delete"] = BridgeMethod(QuilPermission.CALENDAR_WRITE) { ctx, p ->
            androidPermission(ctx, Manifest.permission.WRITE_CALENDAR, Manifest.permission.READ_CALENDAR)
            val id = p.optString("id", "").toLongOrNull() ?: throw BridgeException("bad_args", "id inválido")
            if (!ctx.services.host.confirm("Apagar compromisso", "«${ctx.app.name}» quer apagar um compromisso do seu calendário.", "Apagar")) {
                throw BridgeException("cancelled", "Cancelado pelo usuário")
            }
            withContext(Dispatchers.IO) {
                val n = ctx.services.context.contentResolver.delete(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id), null, null)
                ctx.audit("calendar", "delete")
                JSONObject().put("deleted", n)
            }
        }
        m["calendar.openEditor"] = BridgeMethod(QuilPermission.CALENDAR_WRITE) { ctx, p ->
            val i = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
            p.optString("title", "").takeIf { it.isNotBlank() }?.let { i.putExtra(CalendarContract.Events.TITLE, it) }
            if (p.has("start")) i.putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, p.getLong("start"))
            if (p.has("end")) i.putExtra(CalendarContract.EXTRA_EVENT_END_TIME, p.getLong("end"))
            p.optString("location", "").takeIf { it.isNotBlank() }?.let { i.putExtra(CalendarContract.Events.EVENT_LOCATION, it) }
            p.optString("description", "").takeIf { it.isNotBlank() }?.let { i.putExtra(CalendarContract.Events.DESCRIPTION, it) }
            ctx.services.host.startForResult(i)
            JSONObject().put("opened", true)
        }
    }
}
