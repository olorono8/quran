package android.content
class Assets { fun open(n: String): java.io.InputStream = java.io.File(n).inputStream() }
class Context { val assets = Assets() }
