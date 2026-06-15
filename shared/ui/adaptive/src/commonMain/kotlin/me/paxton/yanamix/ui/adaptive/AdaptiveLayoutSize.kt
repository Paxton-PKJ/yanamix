package me.paxton.yanamix.ui.adaptive

enum class AdaptiveLayoutSize {

    Touch,

    Pointer,

    Remote;

    companion object {
        fun from(
            inputMode: InputMode,
            uiFormFactor: UiFormFactor,
        ): AdaptiveLayoutSize = if (uiFormFactor == UiFormFactor.Tv) {
            Remote
        } else {
            when (inputMode) {
                InputMode.Touch -> Touch
                InputMode.Pointer -> Pointer
                InputMode.Remote -> Remote
            }
        }
    }
}
