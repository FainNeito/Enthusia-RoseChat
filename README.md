![](https://imgur.com/IAyRti3.png)


RoseChat is a chat plugin that allows you to format chat with channels, colors, placeholders, emojis, and more!

### Documentation
Any and all information you need for the plugin should already be included [in our Wiki](https://github.com/Rosewood-Development/RoseChat/wiki)!

### EnthusiaStaff Integration
This fork provides a versioned Bukkit service for staff-channel control, moderation checks, private-message capture, and vanish-safe message visibility. The API is implemented and packaged by RoseChat so consuming plugins can keep the contract compile-only and avoid duplicate runtime classes. See [the staff bridge guide](docs/enthusia-staff-bridge.md) for the API lifecycle and build checks.

### Optional public-chat shadow collection
An opt-in, default-disabled collector for private moderation research. See [the collection and privacy guide](docs/public-chat-shadow-collection.md).

### Support
If there's anything we left out, you have a question, you want to report a bug, or anything else, please [join our Discord server](https://discord.gg/MgUsTBK).  We offer any and all support in our server.

### Server Compatibility
RoseChat is compatible with Spigot and any forks. We recommend using [Paper](https://papermc.io/) to run your server.  CraftBukkit servers will not be compatible with the plugin.

We support Minecraft versions **1.16.5** and newer running **Java 21**.

If you wish to use this plugin on a 1.16.5 server (newer versions do not need this), you will need to use [Paper](https://papermc.io/) (or a fork of Paper), Java 21, and add the flag `-DPaper.IgnoreJavaVersion=true` to your server's startup parameters.
