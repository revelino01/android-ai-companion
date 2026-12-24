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
