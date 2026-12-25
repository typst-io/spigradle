import java.net.URI
import java.util.Base64

plugins {
    base
}

repositories {
    mavenCentral()
}

allprojects {
    group = "io.typst"

    pluginManager.withPlugin("java") {
        val java = extensions["java"] as JavaPluginExtension
        java.toolchain {
            languageVersion.set(JavaLanguageVersion.of(property("java.version")!!.toString().toInt()))
        }
    }
}

val ossrhUsername = providers.gradleProperty("ossrhUsername")
val ossrhPassword = providers.gradleProperty("ossrhPassword")

project.tasks.register("publishCentralPortal") {
    group = "publishing"
    val projectGroup = project.group
    doLast {
        val url =
            URI("https://ossrh-staging-api.central.sonatype.com/manual/upload/defaultRepository/${projectGroup}").toURL()
        println(url)
        val con = url.openConnection() as java.net.HttpURLConnection
        val username = ossrhUsername.get()
        val password = ossrhPassword.get()
        val credential = Base64.getEncoder().encodeToString("$username:$password".toByteArray())
        val authValue = "Bearer $credential"
        con.requestMethod = "POST"
        con.setRequestProperty("Authorization", authValue)
        val responseCode = con.responseCode
        println(responseCode)
        if (responseCode != 200) {
            val body = con.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
            throw GradleException("Failed to upload to Central Portal: HTTP $responseCode $body")
        }
    }
}