// SPDX-License-Identifier: AGPL-3.0-only
package computer.bruce.remote.protocol

/** Wire syntax is kept here, not in the interface or BLE transport. */
interface BruceCommand { val line: String }

enum class Nav(private val key: String) : BruceCommand {
    UP("up"), DOWN("down"), PREVIOUS("prev"), NEXT("next"), SELECT("sel"), ESCAPE("esc");
    override val line get() = "nav $key"
    fun held(): BruceCommand = Raw("$line 600")
}

enum class Display(override val line: String) : BruceCommand {
    START("display start"), STOP("display stop"), INFO("display info");
    // Do not add display dump: it can overflow the firmware's serial task stack.
}

enum class Diagnostic(override val line: String) : BruceCommand {
    INFO("info"), MEMORY("free"), UPTIME("uptime"), DATE("date");
}

enum class Power(override val line: String) : BruceCommand {
    REBOOT("power reboot"), SLEEP("power sleep"), OFF("power off");
}

data class Raw(override val line: String) : BruceCommand
