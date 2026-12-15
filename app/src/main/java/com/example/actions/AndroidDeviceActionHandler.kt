package com.example.actions

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.model.DeviceActionFeedback
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val TAG = "ArushiDeviceActions"

data class ToolExecutionResult(
    val responsePayload: JsonObject,
    val feedback: DeviceActionFeedback,
    val requiresContactsPermission: Boolean = false
)

data class ContactMatch(
    val displayName: String,
    val phoneNumber: String
)

/**
 * Native Android safe device action executor for Arushi Gemini Live tool calls.
 * Enforces strict allowlists, URL scheme validation, Play-compliant ACTION_DIAL calling,
 * and zero-guess contact disambiguation.
 */
class AndroidDeviceActionHandler(
    private val context: Context
) {
    private data class AllowedApp(
        val displayName: String,
        val packageNames: List<String>,
        val fallbackAction: String? = null
    )

    private val allowedApps: Map<String, AllowedApp> = mapOf(
        "whatsapp" to AllowedApp("WhatsApp", listOf("com.whatsapp", "com.whatsapp.w4b")),
        "wa" to AllowedApp("WhatsApp", listOf("com.whatsapp", "com.whatsapp.w4b")),
        "youtube" to AllowedApp("YouTube", listOf("com.google.android.youtube")),
        "yt" to AllowedApp("YouTube", listOf("com.google.android.youtube")),
        "instagram" to AllowedApp("Instagram", listOf("com.instagram.android")),
        "insta" to AllowedApp("Instagram", listOf("com.instagram.android")),
        "spotify" to AllowedApp("Spotify", listOf("com.spotify.music")),
        "maps" to AllowedApp("Google Maps", listOf("com.google.android.apps.maps")),
        "google maps" to AllowedApp("Google Maps", listOf("com.google.android.apps.maps")),
        "chrome" to AllowedApp("Chrome", listOf("com.android.chrome")),
        "browser" to AllowedApp("Chrome", listOf("com.android.chrome")),
        "gmail" to AllowedApp("Gmail", listOf("com.google.android.gm")),
        "email" to AllowedApp("Gmail", listOf("com.google.android.gm")),
        "calendar" to AllowedApp("Calendar", listOf("com.google.android.calendar")),
        "clock" to AllowedApp("Clock", listOf("com.google.android.deskclock")),
        "alarm" to AllowedApp("Clock", listOf("com.google.android.deskclock")),
        "messages" to AllowedApp("Messages", listOf("com.google.android.apps.messaging")),
        "sms" to AllowedApp("Messages", listOf("com.google.android.apps.messaging")),
        "telegram" to AllowedApp("Telegram", listOf("org.telegram.messenger")),
        "settings" to AllowedApp("Settings", emptyList(), Settings.ACTION_SETTINGS),
        "camera" to AllowedApp("Camera", emptyList(), MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
    )

    fun executeTool(toolName: String, args: Map<String, String>): ToolExecutionResult {
        Log.d(TAG, "Executing safe tool '$toolName' with args=$args")
        return when (toolName) {
            "openWhatsApp" -> openWhatsApp()
            "openApp" -> openApp(args["appName"].orEmpty())
            "openUrl" -> openUrl(args["url"].orEmpty())
            "makeCall" -> makeCall(args["phoneNumber"].orEmpty())
            "callContact" -> callContact(args["contactName"].orEmpty())
            else -> ToolExecutionResult(
                responsePayload = buildJsonObject {
                    put("status", "unsupported_tool")
                    put("message", "Tool '$toolName' is not supported on this device.")
                },
                feedback = DeviceActionFeedback(
                    toolName = toolName,
                    summary = "Unsupported action: $toolName",
                    success = false
                )
            )
        }
    }

    fun openWhatsApp(): ToolExecutionResult {
        val candidates = listOf("com.whatsapp", "com.whatsapp.w4b")
        for (pkg in candidates) {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(pkg)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                return try {
                    context.startActivity(launchIntent)
                    ToolExecutionResult(
                        responsePayload = buildJsonObject {
                            put("status", "opened")
                            put("app", "WhatsApp")
                            put("message", "WhatsApp was opened successfully on the device.")
                        },
                        feedback = DeviceActionFeedback("openWhatsApp", "Opened WhatsApp", true)
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "Failed launching WhatsApp", e)
                    ToolExecutionResult(
                        responsePayload = buildJsonObject {
                            put("status", "error")
                            put("message", "Could not launch WhatsApp: ${e.localizedMessage}")
                        },
                        feedback = DeviceActionFeedback("openWhatsApp", "Could not open WhatsApp", false)
                    )
                }
            }
        }

        return ToolExecutionResult(
            responsePayload = buildJsonObject {
                put("status", "not_installed")
                put("message", "WhatsApp is not installed on this device.")
            },
            feedback = DeviceActionFeedback("openWhatsApp", "WhatsApp is not installed", false)
        )
    }

    fun openApp(rawAppName: String): ToolExecutionResult {
        val key = rawAppName.trim().lowercase()
        if (key.isEmpty()) {
            return ToolExecutionResult(
                responsePayload = buildJsonObject {
                    put("status", "invalid_argument")
                    put("message", "No app name was provided.")
                },
                feedback = DeviceActionFeedback("openApp", "Missing app name", false)
            )
        }

        val allowed = allowedApps[key]
            ?: allowedApps.entries.firstOrNull { (k, app) ->
                key.contains(k) || app.displayName.lowercase() == key
            }?.value

        if (allowed == null) {
            return ToolExecutionResult(
                responsePayload = buildJsonObject {
                    put("status", "not_supported")
                    put(
                        "message",
                        "Opening '$rawAppName' is not in the supported safe apps list. Supported apps include WhatsApp, YouTube, Instagram, Spotify, Maps, Chrome, Gmail, Calendar, Clock, Messages, Telegram, Settings, and Camera."
                    )
                },
                feedback = DeviceActionFeedback("openApp", "'$rawAppName' is not supported", false)
            )
        }

        for (pkg in allowed.packageNames) {
            val intent = context.packageManager.getLaunchIntentForPackage(pkg)
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                return try {
                    context.startActivity(intent)
                    ToolExecutionResult(
                        responsePayload = buildJsonObject {
                            put("status", "opened")
                            put("app", allowed.displayName)
                            put("message", "${allowed.displayName} opened successfully.")
                        },
                        feedback = DeviceActionFeedback("openApp", "Opened ${allowed.displayName}", true)
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "Failed opening ${allowed.displayName}", e)
                    ToolExecutionResult(
                        responsePayload = buildJsonObject {
                            put("status", "error")
                            put("message", "Failed to open ${allowed.displayName}: ${e.localizedMessage}")
                        },
                        feedback = DeviceActionFeedback("openApp", "Failed to open ${allowed.displayName}", false)
                    )
                }
            }
        }

        if (allowed.fallbackAction != null) {
            val actionIntent = Intent(allowed.fallbackAction).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(actionIntent)
                return ToolExecutionResult(
                    responsePayload = buildJsonObject {
                        put("status", "opened")
                        put("app", allowed.displayName)
                        put("message", "${allowed.displayName} opened successfully.")
                    },
                    feedback = DeviceActionFeedback("openApp", "Opened ${allowed.displayName}", true)
                )
            } catch (e: Exception) {
                Log.e(TAG, "Fallback action failed for ${allowed.displayName}", e)
            }
        }

        return ToolExecutionResult(
            responsePayload = buildJsonObject {
                put("status", "not_installed")
                put("app", allowed.displayName)
                put("message", "${allowed.displayName} is not installed on this device.")
            },
            feedback = DeviceActionFeedback("openApp", "${allowed.displayName} is not installed", false)
        )
    }

    fun openUrl(rawUrl: String): ToolExecutionResult {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            return ToolExecutionResult(
                responsePayload = buildJsonObject {
                    put("status", "invalid_url")
                    put("message", "No website URL was provided.")
                },
                feedback = DeviceActionFeedback("openUrl", "Invalid website URL", false)
            )
        }

        val normalized = if (!trimmed.contains("://")) {
            "https://$trimmed"
        } else {
            trimmed
        }

        val uri = try {
            Uri.parse(normalized)
        } catch (e: Exception) {
            null
        }

        val scheme = uri?.scheme?.lowercase()
        val host = uri?.host
        if (uri == null || (scheme != "https" && scheme != "http") || host.isNullOrBlank()) {
            return ToolExecutionResult(
                responsePayload = buildJsonObject {
                    put("status", "blocked_url")
                    put("message", "Only valid http or https website URLs are allowed.")
                },
                feedback = DeviceActionFeedback("openUrl", "Blocked unsafe URL", false)
            )
        }

        val viewIntent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(viewIntent)
            ToolExecutionResult(
                responsePayload = buildJsonObject {
                    put("status", "opened")
                    put("url", normalized)
                    put("message", "Opened $host in the browser.")
                },
                feedback = DeviceActionFeedback("openUrl", "Opened $host", true)
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed opening URL $normalized", e)
            ToolExecutionResult(
                responsePayload = buildJsonObject {
                    put("status", "error")
                    put("message", "Could not open website: ${e.localizedMessage}")
                },
                feedback = DeviceActionFeedback("openUrl", "Could not open $host", false)
            )
        }
    }

    fun makeCall(rawPhoneNumber: String): ToolExecutionResult {
        val sanitized = rawPhoneNumber.trim().filter { it.isDigit() || it == '+' }
        if (sanitized.count { it.isDigit() } < 3) {
            return ToolExecutionResult(
                responsePayload = buildJsonObject {
                    put("status", "invalid_number")
                    put("message", "The phone number '$rawPhoneNumber' is not valid.")
                },
                feedback = DeviceActionFeedback("makeCall", "Invalid phone number", false)
            )
        }

        val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$sanitized")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(dialIntent)
            ToolExecutionResult(
                responsePayload = buildJsonObject {
                    put("status", "dialer_opened")
                    put("phoneNumber", sanitized)
                    put(
                        "message",
                        "Opened the phone dialer with $sanitized ready to call. Do not claim the call is already connected; let the user know the dialer is open."
                    )
                },
                feedback = DeviceActionFeedback("makeCall", "Dialer ready: $sanitized", true)
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed opening dialer for $sanitized", e)
            ToolExecutionResult(
                responsePayload = buildJsonObject {
                    put("status", "error")
                    put("message", "Could not open the phone dialer: ${e.localizedMessage}")
                },
                feedback = DeviceActionFeedback("makeCall", "Could not open dialer", false)
            )
        }
    }

    fun callContact(rawContactName: String): ToolExecutionResult {
        val query = rawContactName.trim()
        if (query.isEmpty()) {
            return ToolExecutionResult(
                responsePayload = buildJsonObject {
                    put("status", "invalid_argument")
                    put("message", "No contact name was provided.")
                },
                feedback = DeviceActionFeedback("callContact", "Missing contact name", false)
            )
        }

        val hasContactsPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasContactsPermission) {
            return ToolExecutionResult(
                responsePayload = buildJsonObject {
                    put("status", "permission_required")
                    put(
                        "message",
                        "Contacts permission has not been granted yet. Ask the user to tap 'Allow Contacts' on screen so you can look up $query."
                    )
                },
                feedback = DeviceActionFeedback(
                    toolName = "callContact",
                    summary = "Contacts permission needed to call $query",
                    success = false
                ),
                requiresContactsPermission = true
            )
        }

        val matches = searchContactsByName(query)
        return when {
            matches.isEmpty() -> ToolExecutionResult(
                responsePayload = buildJsonObject {
                    put("status", "not_found")
                    put("query", query)
                    put("message", "No contact matching '$query' was found in the device contacts.")
                },
                feedback = DeviceActionFeedback("callContact", "Contact '$query' not found", false)
            )

            matches.size == 1 -> {
                val contact = matches.first()
                val dialResult = makeCall(contact.phoneNumber)
                ToolExecutionResult(
                    responsePayload = buildJsonObject {
                        put("status", if (dialResult.feedback.success) "dialer_opened" else "error")
                        put("contactName", contact.displayName)
                        put("phoneNumber", contact.phoneNumber)
                        put(
                            "message",
                            if (dialResult.feedback.success) {
                                "Found ${contact.displayName} (${contact.phoneNumber}) and opened the phone dialer ready to call."
                            } else {
                                "Found ${contact.displayName} but could not open the dialer."
                            }
                        )
                    },
                    feedback = DeviceActionFeedback(
                        toolName = "callContact",
                        summary = if (dialResult.feedback.success) {
                            "Dialer ready: ${contact.displayName}"
                        } else {
                            "Could not dial ${contact.displayName}"
                        },
                        success = dialResult.feedback.success
                    )
                )
            }

            else -> {
                // Never guess when multiple contacts match — ask the user to disambiguate!
                val distinctNames = matches.map { it.displayName }.distinct().take(5)
                ToolExecutionResult(
                    responsePayload = buildJsonObject {
                        put("status", "multiple_matches")
                        put("count", matches.size)
                        put("matches", JsonArray(distinctNames.map { JsonPrimitive(it) }))
                        put(
                            "message",
                            "Found ${matches.size} matching contacts: ${distinctNames.joinToString(", ")}. Do not guess; ask the user which one they want to call."
                        )
                    },
                    feedback = DeviceActionFeedback(
                        toolName = "callContact",
                        summary = "Found ${matches.size} matches for '$query'",
                        success = true
                    )
                )
            }
        }
    }

    private fun searchContactsByName(query: String): List<ContactMatch> {
        val results = LinkedHashMap<String, ContactMatch>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        val selection = "LOWER(${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME}) LIKE ?"
        val selectionArgs = arrayOf("%${query.lowercase()}%")

        try {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { cursor ->
                val nameCol = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numberCol = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameCol)?.trim().orEmpty()
                    val number = cursor.getString(numberCol)?.trim().orEmpty()
                    val normalizedNumber = number.filter { it.isDigit() || it == '+' }
                    if (name.isNotEmpty() && normalizedNumber.length >= 3) {
                        val dedupKey = "${name.lowercase()}|$normalizedNumber"
                        results.putIfAbsent(dedupKey, ContactMatch(name, normalizedNumber))
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error querying device contacts", e)
        }

        // Prefer exact case-insensitive match if there is uniquely one exact name match
        val exactMatches = results.values.filter { it.displayName.equals(query, ignoreCase = true) }
        return if (exactMatches.size == 1) exactMatches else results.values.toList()
    }
}
