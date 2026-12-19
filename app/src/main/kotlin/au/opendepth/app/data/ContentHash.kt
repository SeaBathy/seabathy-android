package au.opendepth.app.data

import com.google.gson.Gson

/** A quick hash of a record's contents, to tell whether it changed. */
internal object ContentHash {
    /**
     * [value]'s own hash: for the data classes kept (and lists of them) it follows every field,
     * the photos and records in them too, without writing the whole thing out as JSON. Gson can
     * leave a field null that Kotlin says never is (one missing from an older file), which that
     * hash trips over; such a record is hashed by its JSON instead.
     */
    fun of(value: Any, gson: Gson): Int = try {
        value.hashCode()
    } catch (e: NullPointerException) {
        gson.toJson(value).hashCode()
    }
}
