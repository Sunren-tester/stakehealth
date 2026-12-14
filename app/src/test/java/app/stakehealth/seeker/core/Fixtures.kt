package app.stakehealth.seeker.core

import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

object Fixtures {
    fun text(name: String): String =
        requireNotNull(javaClass.classLoader!!.getResource("fixtures/$name")) { "missing fixture $name" }.readText()

    fun obj(name: String) = JSONObject(text(name))
    fun arr(name: String) = JSONArray(text(name))
    fun b64(s: String): ByteArray = Base64.getDecoder().decode(s)
}
