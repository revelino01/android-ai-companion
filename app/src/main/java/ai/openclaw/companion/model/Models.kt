package ai.openclaw.companion.model

import com.google.gson.annotations.SerializedName

/**
 * Represents a node in the accessibility tree, serializable to JSON for HTTP API responses.
 */
data class TreeNode(
    val className: String,
    val text: String,
    val contentDescription: String,
    @SerializedName("viewId")
    val viewIdResourceName: String,
    val bounds: String,
    val clickable: Boolean = false,
    val scrollable: Boolean = false,
    val checked: Boolean? = null,
    val enabled: Boolean = true,
    val focusable: Boolean = false,
    val selected: Boolean = false,
    val depth: Int = 0,
    val children: List<TreeNode> = emptyList()
)

/**
 * API request/response models
 */

data class TapRequest(val x: Int, val y: Int, val duration: Long? = null, val async: Boolean? = null)

data class SwipeRequest(val x1: Int, val y1: Int, val x2: Int, val y2: Int, val duration: Long? = null, val async: Boolean? = null)

/** mode: "replace" (default) sets the whole text; "insert" types at the cursor and keeps the rest (Android 13+). */
data class TypeRequest(val text: String? = null, val viewId: String? = null, val mode: String? = null)

/** key: back, home, recents, notifications, quick_settings, power, enter, or an editing key (EditKeys); repeat for editing keys. */
data class PressRequest(val key: String? = null, val repeat: Int? = null)

data class ScrollRequest(val viewId: String? = null, val direction: String? = "down")

data class ClickRequest(val viewId: String? = null, val text: String? = null, val x: Int? = null, val y: Int? = null)

/** POST /ui/set: fill an editable node from the latest GET /ui read by its id. */
data class SetValueRequest(val treeId: String? = null, val id: Int? = null, val text: String? = null)

data class FindRequest(val viewId: String? = null, val text: String? = null)

data class IntentRequest(
    val action: String? = null,
    val uri: String? = null,
    val `package`: String? = null,
    val className: String? = null,
    val extras: Map<String, String>? = null
)

data class ApiResponse(
    val success: Boolean,
    val data: Any? = null,
    val error: String? = null
)

/**
 * Settings database request/response models
 */
data class SettingsReadRequest(
    val key: String? = null,
    val prefix: String? = null
)

data class SettingsWriteRequest(
    val key: String? = null,
    val value: String? = null,
    val type: String? = null  // "string", "int", "float"
)

data class SettingsDeleteRequest(
    val key: String? = null
)

data class SettingsValueResponse(
    val key: String,
    val value: Any?,
    val type: String
)

data class SettingsListResponse(
    val namespace: String,
    val count: Int,
    val settings: List<Map<String, Any?>>
)

/** POST /parse/tap: tap element [id] from the parse named [parseId] (the latest one). */
data class ParseTapRequest(val parseId: String? = null, val id: Int? = null)
