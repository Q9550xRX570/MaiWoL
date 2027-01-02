package com.mai.wol.data

/** An extra SSH command with its own button, such as sleep or restart. */
data class DeviceCommand(val name: String, val command: String) {
    companion object {
        private val SEPARATORS = Regex("[\\t\\r\\n]+")

        /** One command per line, name and command split by a tab. Unfinished entries are left out. */
        fun encode(commands: List<DeviceCommand>): String = commands
            .map { DeviceCommand(clean(it.name), clean(it.command)) }
            .filter { it.name.isNotEmpty() && it.command.isNotEmpty() }
            .joinToString("\n") { "${it.name}\t${it.command}" }

        fun decode(stored: String): List<DeviceCommand> = stored.lines().mapNotNull { line ->
            val name = line.substringBefore('\t', "").trim()
            val command = line.substringAfter('\t', "").trim()
            if (name.isEmpty() || command.isEmpty()) null else DeviceCommand(name, command)
        }

        private fun clean(text: String) = text.replace(SEPARATORS, " ").trim()
    }
}
