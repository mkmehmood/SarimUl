package com.example.desktop

import org.json.JSONObject
import java.io.File
import java.util.Properties

/**
 * Loads Firebase Web API key & Project ID for Desktop without embedding secrets in Kotlin code.
 * Sources (in order):
 * 1. Env vars (`SARIM_FIREBASE_API_KEY`, `SARIM_FIREBASE_PROJECT_ID`)
 * 2. `~/.sarim/firebase.properties` (`apiKey`, `projectId`)
 * 3. `app/google-services.json` / `../app/google-services.json` / classpath `/google-services.json`
 */
data class DesktopFirebaseConfig(
  val apiKey: String = "",
  val projectId: String = "",
) {
  val isConfigured: Boolean
    get() = apiKey.isNotBlank() && projectId.isNotBlank()

  companion object {
    fun load(home: File = File(System.getProperty("user.home"), ".sarim")): DesktopFirebaseConfig {
      val envKey = System.getenv("SARIM_FIREBASE_API_KEY")?.trim().orEmpty()
      val envProject = System.getenv("SARIM_FIREBASE_PROJECT_ID")?.trim().orEmpty()
      if (envKey.isNotBlank() && envProject.isNotBlank()) {
        return DesktopFirebaseConfig(apiKey = envKey, projectId = envProject)
      }

      val propFile = File(home, "firebase.properties")
      if (propFile.exists()) {
        val props = Properties()
        runCatching { propFile.inputStream().use { props.load(it) } }
        val pKey = props.getProperty("apiKey")?.trim().orEmpty()
        val pProj = props.getProperty("projectId")?.trim().orEmpty()
        if (pKey.isNotBlank() && pProj.isNotBlank()) {
          return DesktopFirebaseConfig(apiKey = pKey, projectId = pProj)
        }
      }

      val candidates = listOf(
        File("app/google-services.json"),
        File("../app/google-services.json"),
        File("public/assets/aistudio/google-services_4049bf84.json"),
        File("../public/assets/aistudio/google-services_4049bf84.json"),
        File("public/assets/aistudio/google-services_66dc835d.json"),
        File("../public/assets/aistudio/google-services_66dc835d.json"),
      )
      for (file in candidates) {
        if (file.exists()) {
          parseGoogleServicesJson(runCatching { file.readText() }.getOrNull())?.let { return it }
        }
      }

      val resourceJson = runCatching {
        DesktopFirebaseConfig::class.java.getResourceAsStream("/google-services.json")
          ?.bufferedReader()
          ?.use { it.readText() }
      }.getOrNull()
      parseGoogleServicesJson(resourceJson)?.let { return it }

      return DesktopFirebaseConfig()
    }

    internal fun parseGoogleServicesJson(raw: String?): DesktopFirebaseConfig? {
      if (raw.isNullOrBlank()) return null
      return runCatching {
        val root = JSONObject(raw)
        val projectId = root.optJSONObject("project_info")?.optString("project_id")?.trim().orEmpty()
        val apiKey = root.optJSONArray("client")
          ?.optJSONObject(0)
          ?.optJSONArray("api_key")
          ?.optJSONObject(0)
          ?.optString("current_key")
          ?.trim()
          .orEmpty()
        DesktopFirebaseConfig(apiKey = apiKey, projectId = projectId).takeIf { it.isConfigured }
      }.getOrNull()
    }
  }
}
