package com.yassernull.robiangameturbo.core.shaders

import androidx.annotation.StringRes

/** Why a shader mod cannot be added, or shaders not be exported, for the user to read. */
internal class ShaderException(@param:StringRes val reason: Int, vararg val details: Any) : Exception("Shaders: ${details.joinToString()}")
