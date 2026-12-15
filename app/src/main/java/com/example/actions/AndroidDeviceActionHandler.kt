package com.example.actions

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.model.DeviceActionFeedback
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val TAG = "AndroidDeviceActions"

data class ToolExecutionResult(
    val responsePayload: JsonObject,
    val feedback: DeviceActionFeedback,
    val requiresContactsPermission: Boolean = false
)

/**
 * Executes safe, allowlisted native Android device actions requested via Gemini Live tool calls.
 * Always validates intents, never fabricates success, and never guesses ambiguous contacts.
 */
class AndroidDeviceActionHandler(private val context: Context) {

    private data class AllowedApp(
        val displayName: String,
        val aliases: List<String>,
        val packageNames: List<String>,
        val fallbackAction: String? = null
    )

    private val allowedApps = listOf(
        AllowedApp("WhatsApp", listOf("whatsapp", "whats app", "wp"), listOf("com.whatsapp", "com.whatsapp.w4b")),
        AllowedApp("YouTube", listOf("youtube", "yt"), listOf("com.google.android.youtube")),
        AllowedApp("Instagram", listOf("instagram", "insta", "ig"), listOf("com.instagram.android")),
        AllowedApp("Spotify", listOf("spotify"), listOf("com.spotify.music")),
        AllowedApp("Google Maps", listOf("maps", "google maps", "map"), listOf("com.google.android.apps.maps")),
        AllowedApp("Chrome", listOf("chrome", "browser", "google chrome"), listOf("com.android.chrome")),
        AllowedApp("Gmail", listOf("gmail", "mail", "email"), listOf("com.google.android.gm")),
        AllowedApp("Calendar", listOf("calendar"), listOf("com.google.android.calendar")),
        AllowedApp("Clock", listOf("clock", "alarm", "timer"), listOf("com.google.android.deskclock")),
        AllowedApp("Messages", listOf("messages", "sms", "text"), listOf("com.google.android.apps.messaging")),
        AllowedApp("Telegram", listOf("telegram", "tg"), listOf("org.telegram.messenger")),
        AllowedApp("Settings", listOf("settings", "setting"), emptyList(), fallbackAction = Settings.ACTION_SETTINGS),
        AllowedApp("Camera", listOf("camera"), emptyList(), fallbackAction = "android.media.action.STILL_IMAGE_CAMERA")
    )

    fun executeTool(name: String, args: Map<String, String>): ToolExecutionResult {
        return when (name) {
            "openWhatsApp" -> openApp("WhatsApp")
            "openApp" -> openApp(args["appName"].orEmpty())
            "openUrl" -> openUrl(args["url"].orEmpty())
            "makeCall" -> makeCall(args["phoneNumber"].orEmpty())
            "callContact" -> callContact(args["contactName"].orEmpty())
            else -> ToolExecutionResult(
                responsePayload = buildJsonObject {
                    put("status", "unsupported")
                    put("message", "Tool '$name' is not supported on this device.")
                },
                feedback = DeviceActionFeedback(name, "Unsupported action: $name", false)
            )
        }
    }

    private fun openApp(requestedName: String): ToolExecutionResult {
        val normalized = requestedName.trim().lowercase()
        val match = allowedApps.firstOrNull { app ->
            app.displayName.lowercase() == normalized || app.aliases.any { it == normalized || normalized.contains(it) }
        }
        if (match == null) {
            return ToolExecutionResult(
                responsePayload = buildJsonObject {
                    put("status", "unsupported_app")
                    put("message", "'$requestedName' is not in the supported safe app list.")
                },
                feedback = DeviceActionFeedback("openApp", "Unsupported app: $requestedName", false)
            )
        }

        val pm = context.packageManager
        for (pkg in match.packageNames) {
            val launchIntent = pm.getLaunchIntentForPackage(pkg)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                return try {
                    context.startActivity(launchIntent)
                    ToolExecutionResult(
                        responsePayload = buildJsonObject {
                            put("status", "success")
                            put("app", match.displayName)
                        },
                        feedback = DeviceActionFeedback("openApp", "Opened ${match.displayName}", true)
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "Failed launching $pkg", e)
                    ToolExecutionResult(
                        responsePayload = buildJsonObject {
                            put("status", "error")
                            put("message", e.localizedMessage ?: "Launch failed")
                        },
                        feedback = DeviceActionFeedback("openApp", "Could not open ${match.displayName}", false)
                    )
                }
            }
        }

        val fallback = match.fallbackAction
        if (fallback != null) {
            val intent = Intent(fallback).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return try {
                context.startActivity(intent)
                ToolExecutionResult(
                    responsePayload = buildJsonObject {
                        put("status", "success")
                        put("app", match.displayName)
                    },
                    feedback = DeviceActionFeedback("openApp", "Opened ${match.displayName}", true)
                )
            } catch (e: Exception) {
                Log.e(TAG, "Fallback action $fallback failed", e)
                ToolExecutionResult(
                    responsePayload = buildJsonObject {
                        put("status", "error")
                        put("message", e.localizedMessage ?: "Launch failed")
                    },
                    feedback = DeviceActionFeedback("openApp", "Could not open ${match.displayName}", false)
                )
            }
        }

        return ToolExecutionResult(
            responsePayload = buildJsonObject {
                put("status", "not_installed")
                put("message", "${match.displayName} is not installed on this device.")
            },
            feedback = DeviceActionFeedback("openApp", "${match.displayName} is not installed", false)
        )
    }

    private fun openUrl(rawUrl: String): ToolExecutionResult {
        val trimmed = rawUrl.trim()
        val normalizedUrl = if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
            trimmed
        } else if (trimmed.contains('.') && !trimmed.contains(' ')) {
            "https://$trimmed"
        } else {
            return ToolExecutionResult(
                responsePayload = buildJsonObject {
                    put("status", "invalid_url")
                    put("message", "Invalid URL: '$rawUrl'")
                },
                feedback = DeviceActionFeedback("openUrl", "Invalid URL", false)
            )
        }

        val uri = runCatching { Uri.parse(normalizedUrl) }.getOrNull()
        val scheme = uri?.scheme?.lowercase()
        if (uri == null || (scheme != "https" && scheme != "http") || uri.host.isNullOrBlank()) {
            return ToolExecutionResult(
                responsePayload = buildJsonObject {
                    put("status", "invalid_url")
                    put("message", "Only valid http/https URLs are allowed.")
                },
                feedback = DeviceActionFeedback("openUrl", "Blocked unsafe URL", false)
            )
        }

        return try {
            val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            ToolExecutionResult(
                responsePayload = buildJsonObject {
                    put("status", "success")
                    put("url", normalizedUrl)
                },
                feedback = DeviceActionFeedback("openUrl", "Opened ${uri.host}", true)
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed opening URL $normalizedUrl", e)
            ToolExecutionResult(
                responsePayload = buildJsonObject {
                    put("status", "error")
                    put("message", e.localizedMessage ?: "Could not open URL")
                },
                feedback = DeviceActionFeedback("openUrl", "Failed opening browser", false)
            )
        }
    }

    private fun makeCall(rawNumber: String): ToolExecutionResult {
        val sanitized = rawNumber.trim().filter { it.isDigit() || it == '+' }
        if (sanitized.length < 3) {
            return ToolExecutionResult(
                responsePayload = buildJsonObject {
                    put("status", "invalid_number")
                    put("message", "Phone number '$rawNumber' is invalid.")
                },
                feedback = DeviceActionFeedback("makeCall", "Invalid phone number", false)
            )
        }

        return try {
            val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$sanitized"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(dialIntent)
            ToolExecutionResult(
                responsePayload = buildJsonObject {
                    put("status", "success")
                    put("dialed", sanitized)
                },
                feedback = DeviceActionFeedback("makeCall", "Opened dialer for $sanitized", true)
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed opening dialer", e)
            ToolExecutionResult(
                responsePayload = buildJsonObject {
                    put("status", "error")
                    put("message", e.localizedMessage ?: "Dialer unavailable")
                },
                feedback = DeviceActionFeedback("makeCall", "Dialer unavailable", false)
            )
        }
    }

    private fun callContact(contactName: String): ToolExecutionResult {
        val query = contactName.trim()
        if (query.isEmpty()) {
            return ToolExecutionResult(
                responsePayload = buildJsonObject {
                    put("status", "invalid_contact")
                    put("message", "No contact name provided.")
                },
                feedback = DeviceActionFeedback("callContact", "Missing contact name", false)
            )
        }

        val hasPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasPermission) {
            return ToolExecutionResult(
                responsePayload = buildJsonObject {
                    put("status", "permission_required")
                    put("message", "Contacts permission is needed before searching for '$query'.")
                },
                feedback = DeviceActionFeedback("callContact", "Contacts permission needed", false),
                requiresContactsPermission = true
            )
        }

        val matches = LinkedHashMap<String, String>()
        try {
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            )
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
                arrayOf("%$query%"),
                null
            )?.use { cursor ->
                val nameCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext() && matches.size < 5) {
                    val name = cursor.getString(nameCol)?.trim().orEmpty()
                    val num = cursor.getString(numCol)?.trim().orEmpty()
                    if (name.isNotEmpty() && num.isNotEmpty()) {
                        matches.putIfAbsent(name, num)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Contacts query failed", e)
            return ToolExecutionResult(
                responsePayload = buildJsonObject {
                    put("status", "error")
                    put("message", e.localizedMessage ?: "Failed searching contacts")
                },
                feedback = DeviceActionFeedback("callContact", "Contact search failed", false)
            )
        }

        if (matches.isEmpty()) {
            return ToolExecutionResult(
                responsePayload = buildJsonObject {
                    put("status", "not_found")
                    put("message", "No contact matching '$query' was found.")
                },
                feedback = DeviceActionFeedback("callContact", "No contact found for $query", false)
            )
        }

        if (matches.size > 1) {
            val names = matches.keys.joinToString(", ")
            return ToolExecutionResult(
                responsePayload = buildJsonObject {
                    put("status", "ambiguous")
                    put("matches", JsonPrimitive(names))
                    put("message", "Multiple contacts matched '$query': $names. Ask the user to clarify.")
                },
                feedback = DeviceActionFeedback("callContact", "Multiple matches: $names", false)
            )
        }

        val (matchedName, number) = matches.entries.first()
        val dialRes = makeCall(number)
        return dialRes.copy(
            feedback = DeviceActionFeedback(
                "callContact",
                if (dialRes.feedback.success) "Dialing $matchedName" else dialRes.feedback.summary,
                dialRes.feedback.success
            )
        )
    }
}
