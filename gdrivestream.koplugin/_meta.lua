local _ = require("gettext")

return {
    name = "gdrivestream",
    fullname = _("Google Drive Stream"),
    description = _("Links your Google Drive or a specific folder to KOReader and streams books directly in RAM (/tmp tmpfs) and audiobooks to an external player, without downloading anything to device storage."),
    version = "1.10.1",
}
