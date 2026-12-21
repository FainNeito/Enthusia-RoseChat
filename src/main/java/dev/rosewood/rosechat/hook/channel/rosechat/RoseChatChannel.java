package dev.rosewood.rosechat.hook.channel.rosechat;

import dev.rosewood.rosechat.RoseChat;
import dev.rosewood.rosechat.api.RoseChatAPI;
import dev.rosewood.rosechat.api.chatbridge.OutboundChatRenderBridgeCoordinator;
import dev.rosewood.rosechat.api.staff.ChannelClassification;
import dev.rosewood.rosechat.api.event.message.MessageReceivedEvent;
import dev.rosewood.rosechat.api.event.message.PostParseMessageEvent;
import dev.rosewood.rosechat.api.event.message.PreParseMessageEvent;
import dev.rosewood.rosechat.chat.PlayerMentions;
import dev.rosewood.rosechat.chat.channel.Channel;
import dev.rosewood.rosechat.chat.channel.ChannelMessageOptions;
import dev.rosewood.rosechat.config.Settings;
import dev.rosewood.rosechat.hook.channel.ChannelProvider;
import dev.rosewood.rosechat.hook.channel.rosechat.condition.ConditionalChannel;
import dev.rosewood.rosechat.manager.LocaleManager;
import dev.rosewood.rosechat.message.DeletableMessage;
import dev.rosewood.rosechat.message.MessageDirection;
import dev.rosewood.rosechat.message.MessageUtils;
import dev.rosewood.rosechat.message.RosePlayer;
import dev.rosewood.rosechat.message.tokenizer.MessageOutputs;
import dev.rosewood.rosechat.message.tokenizer.composer.ChatComposer;
import dev.rosewood.rosechat.message.MessageRules;
import dev.rosewood.rosechat.message.contents.MessageContents;
import dev.rosewood.rosechat.message.RoseMessage;
import dev.rosewood.rosegarden.utils.NMSUtil;
import dev.rosewood.rosegarden.utils.StringPlaceholders;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;

public class RoseChatChannel extends ConditionalChannel implements Spyable {

    private static final PlayerMentions MENTIONS = new PlayerMentions();

    // Channel Settings
    protected int radius;
    protected boolean autoJoin;
    protected boolean visibleAnywhere;
    protected boolean joinable;
    protected boolean keepFormatOverBungee;
    protected List<String> worlds;
    protected List<String> servers;
    private boolean shadowUnconditionalAudience;

    public RoseChatChannel(ChannelProvider provider) {
        super(provider);
    }

    @Override
    public void onLoad(String id, ConfigurationSection config) {
        super.onLoad(id, config);

        // Set settings specifically for RoseChat Channels
        this.radius = config.contains("radius") ? config.getInt("radius") : -1;
        this.autoJoin = config.contains("auto-join") && config.getBoolean("auto-join");
        this.visibleAnywhere = config.contains("visible-anywhere") && config.getBoolean("visible-anywhere");
        this.joinable = !config.contains("joinable") || config.getBoolean("joinable");
        this.keepFormatOverBungee = config.contains("keep-format") && config.getBoolean("keep-format");
        this.worlds = config.contains("worlds") ? config.getStringList("worlds") : new ArrayList<>();
        this.servers = config.contains("servers") ? config.getStringList("servers") : new ArrayList<>();
        this.shadowUnconditionalAudience = !config.contains("join-conditions") && !config.contains("receive-conditions");
    }

     // Auto Join Functions

    @Override
    public boolean onLogin(RosePlayer player) {
        return this.getJoinCondition(player) &&
                (this.autoJoin &&
                        (this.worlds.isEmpty() || this.worlds.contains(player.asPlayer().getWorld().getName())));
    }

    @Override
    public boolean onWorldJoin(RosePlayer player, World from, World to) {
        if (this.worlds.isEmpty() || !this.autoJoin)
            return false;

        // No point in joining again if the new world is linked too.
        if ((from != null && this.worlds.contains(from.getName())) && this.worlds.contains(to.getName()))
            return false;

        // Join the channel if the world is linked to the channel.
        return this.getJoinCondition(player) && this.worlds.contains(to.getName());
    }

    @Override
    public boolean onWorldLeave(RosePlayer player, World from, World to) {
        if (this.worlds.isEmpty() || !this.autoJoin)
            return false;

        // No point in leaving if the new world is linked too.
        if (this.worlds.contains(from.getName()) && this.worlds.contains(to.getName()))
            return false;

        // Leave the channel if the world is linked to the channel.
        return this.worlds.contains(from.getName());
    }

     /** Only the ordinary unrestricted server-wide channel is eligible for shadow observation. */
    public final boolean isShadowPublicChannel() {
        return this.getClass() == RoseChatChannel.class && this.visibleAnywhere && this.joinable
                && this.radius == -1 && this.worlds.isEmpty() && this.shadowUnconditionalAudience
                && !this.hasAudienceConditions();
    }

    // Recipient Functions

    /**
     * Retrieves a list of players who should receive messages when visible-anywhere is enabled.
     * @param sender The {@link RosePlayer} who is sending the message.
     * @param world The {@link World} to get the players from, will be null if the world is not needed.
     * @return A {@link List<Player>} of recipients.
     */
    public List<Player> getVisibleAnywhereRecipients(RosePlayer sender, World world) {
        List<Player> recipients = new ArrayList<>();
        if (world == null) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                if (this.getReceiveCondition(sender, new RosePlayer(player)))
                    recipients.add(player);
            }
        } else {
            for (Player player : world.getPlayers()) {
                if (this.getReceiveCondition(sender, new RosePlayer(player)))
                    recipients.add(player);
            }
        }

        return recipients;
    }

    /**
     * Retrieves a list of players who should receive messages when visible-anywhere is not enabled.
     * @param sender The {@link RosePlayer} who is sending the message.
     * @param world The {@link World} to get the players from, will be null if the world is not needed.
     * @return A {@link List<Player>} of recipients.
     */
    public List<Player> getMemberRecipients(RosePlayer sender, World world) {
        List<Player> recipients = new ArrayList<>();

        for (UUID member : this.members) {
            Player player = Bukkit.getPlayer(member);
            if (player != null)
                recipients.add(player);
        }

        return recipients;
    }

    @Override
    public Set<Player> getIntendedRecipients(RosePlayer sender, boolean includeSpies) {
        Set<Player> recipients = new HashSet<>();
        if (sender.isPlayer())
            recipients.add(sender.asPlayer());

        if (this.radius != -1 && sender.isPlayer()) {
            Location location = sender.asPlayer().getLocation();
            if (location.getWorld() == null)
                return new HashSet<>();

            if (this.visibleAnywhere) {
                for (Player player : this.getVisibleAnywhereRecipients(sender, location.getWorld())) {
                    if (player.getLocation().distance(location) <= this.radius)
                        recipients.add(player);
                }
            } else {
                for (Player player : this.getMemberRecipients(sender, location.getWorld())) {
                    if (player.getLocation().distance(location) <= this.radius)
                        recipients.add(player);
                }
            }
        } else {
            if (this.visibleAnywhere)
                recipients.addAll(this.getVisibleAnywhereRecipients(sender, null));
            else
                recipients.addAll(this.getMemberRecipients(sender, null));
        }

        if (includeSpies)
            recipients.addAll(this.getSpies((player) -> true));

        return recipients;
    }

    // Send Functions

    @Override
    public void send(ChannelMessageOptions options) {
        if (this.handleSlowmode(options))
            return;

        RoseChatAPI api = RoseChatAPI.getInstance();

        // This message is likely sent from another server.
        if (options.messageId() != null) {
            RoseMessage message = RoseMessage.forChannel(options.sender(), this);
            message.setPlayerInput(options.message());
            message.setUUID(options.messageId());
            message.setPlaceholders(this.getInfoPlaceholders().build());

            if (!this.passesStaffPreflight(options, message))
                return;

            if (options.isJson()) {
                this.send(options, message, MessageDirection.SERVER_TO_SERVER_RAW, new MessageRules());
            } else {
                // Apply filters if it was sent from another server.
                MessageRules rules = new MessageRules().applyAllFilters();
                this.send(options, message, MessageDirection.SERVER_TO_SERVER, rules);
            }

            return;
        }

        // This message is likely sent from discord to minecraft.
        if (options.wrapper() != null) {
            this.sendDiscordAfterPreflight(options);
            return;
        }

        // If there is no sender, the message should be handled differently.
        if (options.sender() == null) {
            if (api.isBungee())
                this.sendStringToServers(options.message());

            if (this.visibleAnywhere) {
                this.sendStringToVisibleAnywhere(options.message());
            } else if (!this.worlds.isEmpty()) {
                this.sendStringToWorlds(options.message());
            } else {
                this.sendStringToMembers(options.message());
            }

            return;
        }

        // Handle messages to be sent on this server.

        // Return if the channel has a format set, but it is specifically empty.
        String format = this.settings.getFormats().get("chat");
        if (format != null && format.isEmpty())
            return;

        RoseMessage message = RoseMessage.forChannel(options.sender(), this);
        message.setPlaceholders(this.getInfoPlaceholders().build());

        if (!this.passesStaffPreflight(options, message))
            return;

        // Apply the rules for this message or return if the message was blocked.
        MessageRules rules;
        if (options.bypassMessageRules()) {
            message.setPlayerInput(options.message());
            rules = new MessageRules();
        } else {
            rules = this.applyRules(message, options.message());
        }
        if (rules == null)
            return;

        this.send(options, message, MessageDirection.PLAYER_TO_SERVER, rules);
    }

    // Send To Functions

    private void sendToPlayer(RoseMessage message, RosePlayer receiver, MessageDirection direction,
                              String format, ChannelMessageOptions options) {
        this.sendToPlayer(message, receiver, direction, format, options.discordId(), null, false, options.playerChatOrigin());
    }

    private void sendToPlayer(RoseMessage message, RosePlayer receiver, MessageDirection direction,
                              String format, String discordId, PendingPrivateChat pendingPrivateChat,
                              boolean spy, boolean playerChatOrigin) {
        // Don't send the message if the receiver can't receive it.
        if (!this.canPlayerReceiveMessage(message.getSender(), receiver))
            return;

        if (RoseChat.getInstance().getStaffService() != null
                && !RoseChat.getInstance().getStaffService()
                        .canReceiveChannelMessage(message, receiver, this.getId()))
            return;

        // Send the message to the player asynchronously.
        RoseChat.MESSAGE_THREAD_POOL.execute(() -> {
            Consumer<String> acceptedPrivateChat = this.preparePrivateChat(pendingPrivateChat);
            MessageOutputs outputs;
            boolean mentionChannel = PlayerMentions.allowed(this.getId(),
                    playerChatOrigin && direction == MessageDirection.PLAYER_TO_SERVER && discordId == null, spy);

            // If the message is a JSON message, parse it before sending.
            if (direction == MessageDirection.SERVER_TO_SERVER_RAW) {
                String jsonMessage = MessageUtils.applyJSONPlaceholders(message.getPlayerInput());
                MessageContents parsedMessage = MessageUtils.parseJSONMessage(receiver, jsonMessage);

                PostParseMessageEvent event = new PostParseMessageEvent(message, receiver,
                        MessageDirection.SERVER_TO_SERVER_RAW, parsedMessage);
                Bukkit.getPluginManager().callEvent(event);

                if (event.isCancelled())
                    return;

                parsedMessage = event.getContents();
                outputs = event.getContents().outputs();

                receiver.send(parsedMessage);
                if (receiver.getPlayerData() != null)
                    receiver.getPlayerData().getMessageLog().addDeletableMessage(
                            new DeletableMessage(message.getUUID(), ChatComposer.json().composeBungee(parsedMessage.buildComponents()),
                                    false, null, this.getId()));

                Bukkit.getPluginManager().callEvent(new MessageReceivedEvent(message, parsedMessage, receiver));
            } else {
                PreParseMessageEvent preParseEvent = new PreParseMessageEvent(message, receiver, direction);
                Bukkit.getPluginManager().callEvent(preParseEvent);

                if (preParseEvent.isCancelled())
                    return;

                MessageContents components = discordId == null ?
                        message.parse(receiver, format) : message.parseMessageFromDiscord(receiver, format, discordId);

                String beforePostParse = pendingPrivateChat == null ? null : canonicalRender(components);
                PostParseMessageEvent postParseEvent = new PostParseMessageEvent(message, receiver, direction, components);
                Bukkit.getPluginManager().callEvent(postParseEvent);

                if (postParseEvent.isCancelled())
                    return;

                outputs = postParseEvent.getContents().outputs();

                boolean mention = mentionChannel && message.getSender().isPlayer() && receiver.isPlayer()
                        && !receiver.getUUID().equals(message.getSender().getUUID())
                        && PlayerMentions.matches(message.getPlayerInput(), receiver.getRealName());
                if (!mention || !deliverMention(message.getSender(), receiver, postParseEvent.getContents()))
                    receiver.send(postParseEvent.getContents());

                if (acceptedPrivateChat != null && pendingPrivateChat != null && beforePostParse != null
                        && pendingPrivateChat.message().text().equals(message.getPlayerInput())
                        && beforePostParse.equals(canonicalRender(postParseEvent.getContents()))) {
                    this.notifyPrivateChatAccepted(acceptedPrivateChat, postParseEvent.getContents());
                }

                DeletableMessage deletableMessage = message.createDeletableMessage(
                        postParseEvent.getContents().build(ChatComposer.json()), discordId);

                if (receiver.getPlayerData() != null)
                    receiver.getPlayerData().getMessageLog().addDeletableMessage(deletableMessage);

                Bukkit.getPluginManager().callEvent(new MessageReceivedEvent(message, components, receiver));
            }

            if (outputs.getMessage() != null)
                receiver.send(outputs.getMessage());

            if (message.getSender().getUUID() != null && message.getSender().getUUID().equals(receiver.getUUID())) {
                Bukkit.getScheduler().runTask(RoseChat.getInstance(), () -> {
                    for (String command : outputs.getServerCommands())
                        Bukkit.dispatchCommand(Bukkit.getConsoleSender(),
                                command.replace("%player%", message.getSender().getRealName()));

                    for (String command : outputs.getPlayerCommands())
                        Bukkit.dispatchCommand(message.getSender().isPlayer() ? message.getSender().asPlayer() : Bukkit.getConsoleSender(),
                                command.replace("%player%", message.getSender().getRealName()));
                });
            }

            if (!receiver.isPlayer())
                return;

            // A native @tag may also have matched. Never play both cues.
            if (mentionChannel || spy || !outputs.getTaggedPlayers().contains(receiver.getUUID()))
                return;

            if ((receiver.getPlayerData() != null && !receiver.getPlayerData().hasTagSounds()) || outputs.getSound() == null)
                return;

            Player player = receiver.asPlayer();
            player.playSound(player.getLocation(), outputs.getSound(), 1.0f, 1.0f);
        });
    }

    private boolean acceptsMention(RosePlayer sender, RosePlayer receiver) {
        var data = receiver.getPlayerData();
        Player from = sender.asPlayer();
        Player to = receiver.asPlayer();
        return data != null && data.hasTagSounds() && !data.isChannelHidden(this.getId())
                && !data.getIgnoringPlayers().contains(sender.getUUID())
                && from != null && to != null && from.canSee(to) && to.canSee(from)
                && !MessageUtils.isPlayerVanished(to) && !MessageUtils.isPlayerVanished(from);
    }

    private boolean deliverMention(RosePlayer sender, RosePlayer receiver, MessageContents contents) {
        if (!NMSUtil.isPaper() || !acceptsMention(sender, receiver))
            return false;

        var rendered = contents.build(ChatComposer.adventure().decorated());
        var highlighted = PlayerMentions.highlight(rendered, receiver.getRealName());
        Player target = receiver.asPlayer();
        // A native @tag may be rendered as the recipient's nickname.
        if (target == null || (rendered == highlighted && !contents.outputs().getTaggedPlayers().contains(receiver.getUUID())))
            return false;

        target.sendMessage(highlighted);
        Bukkit.getScheduler().runTask(RoseChat.getInstance(), () -> {
            if (target.isOnline() && receiver.asPlayer() == target && acceptsMention(sender, receiver)
                    && MENTIONS.claim(target.getUniqueId(), System.nanoTime() / 1_000_000L))
                target.playSound(target.getLocation(), "minecraft:block.note_block.pling", 0.55f, 1.25f);
        });
        return true;
    }

    private void publishToOutboundBridge(
            RoseMessage message,
            MessageDirection direction,
            String lineFormat
    ) {
        if (!shouldPublishOutboundBridge(direction, this.getSettings().shouldSendBungeeToDiscord()))
            return;

        RoseChat plugin = RoseChat.getInstance();
        if (plugin.getStaffService() == null)
            return;

        UUID eventId = message.getUUID();
        UUID senderId = message.getSender().getUUID();
        String plainText = message.getPlayerInput();
        String displayName = message.getSender().getRealName();
        if (displayName == null || displayName.isBlank())
            displayName = message.getSender().getName();

        if (eventId == null || senderId == null || plainText == null
                || displayName == null || displayName.isBlank())
            return;

        ChannelClassification classification = plugin.getStaffService().classifyChannel(this.getId());
        String resolvedDisplayName = displayName;
        if (plugin.getOutboundChatRenderBridgeRuntime().installed()) {
            try {
                RoseChat.MESSAGE_THREAD_POOL.execute(() -> this.publishRenderedOrFallback(
                        plugin,
                        message,
                        eventId,
                        senderId,
                        resolvedDisplayName,
                        plainText,
                        lineFormat,
                        classification
                ));
                return;
            } catch (RuntimeException failure) {
                // Renderer scheduling is best-effort; fall through to the existing plain bridge.
            }
        }

        this.publishPlainOutbound(
                plugin,
                eventId,
                senderId,
                resolvedDisplayName,
                plainText,
                classification
        );
    }

    private void publishRenderedOrFallback(
            RoseChat plugin,
            RoseMessage message,
            UUID eventId,
            UUID senderId,
            String displayName,
            String canonicalPlainText,
            String lineFormat,
            ChannelClassification classification
    ) {
        try {
            MessageContents body = message.parseMessageForDiscordTransport(
                    message.getSender(),
                    "{message}"
            );
            MessageContents line = message.parseMessageForDiscordTransport(
                    message.getSender(),
                    lineFormat == null ? "{message}" : lineFormat
            );

            OutboundChatRenderBridgeCoordinator.DispatchResult result =
                    plugin.getOutboundChatRenderBridgeRuntime().publish(
                            eventId,
                            senderId,
                            displayName,
                            canonicalPlainText,
                            this.getId(),
                            classification,
                            body.build(ChatComposer.plain()),
                            body.build(ChatComposer.markdown()),
                            body.build(ChatComposer.json()),
                            line.build(ChatComposer.plain()),
                            line.build(ChatComposer.markdown()),
                            line.build(ChatComposer.json())
                    );

            if (result != OutboundChatRenderBridgeCoordinator.DispatchResult.NO_BRIDGE
                    && result != OutboundChatRenderBridgeCoordinator.DispatchResult.BACKPRESSURE
                    && result != OutboundChatRenderBridgeCoordinator.DispatchResult.FAILED) {
                return;
            }
        } catch (RuntimeException failure) {
            // Styled Discord rendering is optional; plain V1 remains the migration fallback.
        }

        this.publishPlainOutbound(
                plugin,
                eventId,
                senderId,
                displayName,
                canonicalPlainText,
                classification
        );
    }

    private void publishPlainOutbound(
            RoseChat plugin,
            UUID eventId,
            UUID senderId,
            String displayName,
            String plainText,
            ChannelClassification classification
    ) {
        plugin.getOutboundChatBridgeRuntime().publish(
                eventId,
                senderId,
                displayName,
                plainText,
                this.getId(),
                classification
        );
    }

    static boolean shouldPublishOutboundBridge(
            MessageDirection direction,
            boolean sendNetworkMessagesToDiscord
    ) {
        return direction == MessageDirection.PLAYER_TO_SERVER
                || (direction == MessageDirection.SERVER_TO_SERVER && sendNetworkMessagesToDiscord);
    }

    private void sendToDiscord(RoseMessage message, MessageDirection direction) {
        if (!shouldSendLegacyDiscord(
                RoseChat.getInstance().getLegacyDiscordChatSuppression().suppressed(),
                direction,
                this.getSettings().shouldSendBungeeToDiscord()))
            return;

        RoseChatAPI api = RoseChatAPI.getInstance();
        if (api.getDiscord() == null || this.getSettings().getDiscord() == null || !Settings.USE_DISCORD.get())
            return;

        if (this.settings.getFormats().get("minecraft-to-discord") == null ) {
            RoseChat.getInstance().getLogger().warning("Unable to send message to Discord. 'minecraft-to-discord' format could not be found for channel '" + this.getId() + "'");
            return;
        }

        RoseChat.MESSAGE_THREAD_POOL.execute(() ->
                api.getDiscord().sendMessage(message, this, this.getSettings().getDiscord()));
    }

    static boolean shouldSendLegacyDiscord(
            boolean suppressed,
            MessageDirection direction,
            boolean sendNetworkMessagesToDiscord
    ) {
        if (suppressed || direction == null)
            return false;
        if (direction == MessageDirection.SERVER_TO_SERVER)
            return sendNetworkMessagesToDiscord;
        return direction != MessageDirection.DISCORD_TO_MINECRAFT
                && direction != MessageDirection.SERVER_TO_SERVER_RAW;
    }

    private void sendToBungee(RoseMessage message, MessageDirection direction) {
        if (direction == MessageDirection.SERVER_TO_SERVER || direction == MessageDirection.SERVER_TO_SERVER_RAW
                || direction == MessageDirection.DISCORD_TO_MINECRAFT)
            return;

        RoseChatAPI api = RoseChatAPI.getInstance();
        if (!api.isBungee())
            return;

        for (String server : this.servers) {
            if (this.keepFormatOverBungee) {
                RoseChat.MESSAGE_THREAD_POOL.execute(() ->
                        api.getBungeeManager().sendChannelMessage(message.getSender(), server, this.getId(), message.getUUID(), true,
                                message.parseBungeeMessage(message.getSender(),
                                                this.getSettings().getFormats().get("chat")).build(ChatComposer.json())));
            } else {
                api.getBungeeManager().sendChannelMessage(message.getSender(), server, this.getId(),
                        message.getUUID(), false, message.getPlayerInput());
            }
        }
    }

    private void sendToConsole(RoseMessage message, MessageDirection direction, String format, String discordId) {
        if (direction != MessageDirection.PLAYER_TO_SERVER && direction != MessageDirection.DISCORD_TO_MINECRAFT)
            return;

        RosePlayer console = new RosePlayer(Bukkit.getConsoleSender());

        PreParseMessageEvent preParseEvent = new PreParseMessageEvent(message, console, direction);
        Bukkit.getPluginManager().callEvent(preParseEvent);
        if (preParseEvent.isCancelled())
            return;

        // Offline Vault lookups can require a database round trip. Use the same
        // parsing pool as player recipients while keeping console events on the server thread.
        if (direction == MessageDirection.DISCORD_TO_MINECRAFT && message.getSender().isOffline()) {
            RoseChat plugin = RoseChat.getInstance();
            RoseChat.MESSAGE_THREAD_POOL.execute(() -> {
                MessageContents components = message.parseMessageFromDiscord(console, format, discordId);
                if (plugin.isEnabled()) {
                    Bukkit.getScheduler().runTask(plugin,
                            () -> this.finishConsoleMessage(message, console, direction, components));
                }
            });
            return;
        }

        MessageContents components = direction == MessageDirection.PLAYER_TO_SERVER ?
                message.parse(console, format) :
                message.parseMessageFromDiscord(console, format, discordId);
        this.finishConsoleMessage(message, console, direction, components);
    }

    private void finishConsoleMessage(RoseMessage message, RosePlayer console, MessageDirection direction,
                                      MessageContents components) {
        PostParseMessageEvent postParseEvent = new PostParseMessageEvent(message, console, direction, components);
        Bukkit.getPluginManager().callEvent(postParseEvent);
        if (postParseEvent.isCancelled())
            return;

        components = postParseEvent.getContents();

        console.send(components);
        Bukkit.getPluginManager().callEvent(new MessageReceivedEvent(message, components, console));
    }

    private void sendToVisibleAnywhere(RoseMessage message, MessageDirection direction, String format, ChannelMessageOptions options) {
        RosePlayer sender = message.getSender();

        // If this channel is visible anywhere and has a radius,
        // it should send the message to players in the radius without them joining.
        // Radius messages can only be sent by players.
        if (this.radius != -1 && sender.isPlayer()) {
            Location location = sender.asPlayer().getLocation();
            if (location.getWorld() == null)
                return;

            // Loop through all the players in the world and check if they are within distance.
            for (Player player : this.getVisibleAnywhereRecipients(sender, location.getWorld())) {
                // Avoid sending the message to the sender.
                if (sender.isPlayer() && sender.getUUID().equals(player.getUniqueId()))
                    continue;

                // Send the message if the player is in distance.
                if (player.getLocation().distance(location) <= this.radius)
                    this.sendToPlayer(message, new RosePlayer(player), direction, format, options);
            }

            // Allow spies who are not in the same world to see the message.
            Predicate<Player> condition = player ->
                    !player.getWorld().getName().equals(location.getWorld().getName())
                            || (player.getWorld().getName().equals(location.getWorld().getName())
                                && player.getLocation().distance(location) >= this.radius);
            this.sendToSpies(condition, message, direction);
            return;
        }

        // If radius is not enabled, send to all players.
        for (Player player : this.getVisibleAnywhereRecipients(message.getSender(), null)) {
            // Avoid sending the message to the sender.
            if (sender.isPlayer() && sender.getUUID().equals(player.getUniqueId()))
                continue;

            this.sendToPlayer(message, new RosePlayer(player), direction, format, options);
        }

        this.sendToSpies(null, message, direction);
    }

    private void sendToChannelMembers(RoseMessage message, MessageDirection direction, String format, ChannelMessageOptions options) {
        RosePlayer sender = message.getSender();

        // Send the message to all the channel members in the radius.
        if (this.radius != -1 && sender.isPlayer()) {
            Location location = sender.asPlayer().getLocation();
            if (location.getWorld() == null)
                return;

            for (Player player : this.getMemberRecipients(sender, null)) {
                if (sender.isPlayer() && sender.getUUID().equals(player.getUniqueId()))
                    continue;

                if (!player.getWorld().getName().equals(location.getWorld().getName()))
                    continue;

                if (player.getLocation().distance(location) <= this.radius)
                    this.sendToPlayer(message, new RosePlayer(player), direction, format, options);
            }

            // Allow spies who are not in the same world to see the message.
            Predicate<Player> condition = player -> !this.members.contains(player.getUniqueId())
                    || (this.members.contains(player.getUniqueId()) &&
                            (!player.getWorld().getName().equals(location.getWorld().getName())
                            || (player.getWorld().getName().equals(location.getWorld().getName())
                                    && player.getLocation().distance(location) > this.radius)));
            this.sendToSpies(condition, message, direction);
        } else if (!this.worlds.isEmpty()) {
            // The player must be in the channel and a world to receive the message.
            for (Player player : this.getMemberRecipients(sender, null)) {
                if (sender.isPlayer() && sender.getUUID().equals(player.getUniqueId()))
                    continue;

                if (!this.worlds.contains(player.getWorld().getName()))
                    continue;

                this.sendToPlayer(message, new RosePlayer(player), direction, format, options);
            }

            Predicate<Player> condition = player -> !this.members.contains(player.getUniqueId())
                    || (this.members.contains(player.getUniqueId())
                    && !this.worlds.contains(player.getWorld().getName()));
            this.sendToSpies(condition, message, direction);
        } else {
            // No other conditions to worry about, send directly to all members.
            for (Player player : this.getMemberRecipients(sender, null)) {
                if (sender.isPlayer() && sender.getUUID().equals(player.getUniqueId()))
                    continue;

                this.sendToPlayer(message, new RosePlayer(player), direction, format, options);
            }

            Predicate<Player> condition = player -> !this.members.contains(player.getUniqueId());
            this.sendToSpies(condition, message, direction);
        }
    }

    private void sendToSpies(Predicate<Player> condition, RoseMessage message, MessageDirection direction) {
        if (this.requiresPrivateLocalOnly())
            return;
        List<Player> spies = this.getSpies(condition);
        for (Player spy : spies) {
            if (spy == null)
                continue;

            if (this.members.contains(spy.getUniqueId()))
                continue;

            if (new RosePlayer(spy).getChannel() == this)
                continue;

            // Avoid sending the message to the sender.
            if (message.getSender().getUUID() != null && message.getSender().getUUID().equals(spy.getUniqueId()))
                continue;

            this.sendToPlayer(message, new RosePlayer(spy), direction, Settings.CHANNEL_SPY_FORMAT.get(), null, null, true, false);
        }
    }

    private void send(ChannelMessageOptions options, RoseMessage message, MessageDirection direction, MessageRules rules) {
        boolean localOnly = this.requiresPrivateLocalOnly();
        if (localOnly) {
            var staff = RoseChat.getInstance().getStaffService();
            if (staff == null || !supportsPrivateAcceptSignal(direction, options.playerChatOrigin(), options.isJson(),
                    options.bypassStaffBridge(), options.bypassMessageRules(), staff.classifyChannel(this.getId())))
                return;
        }
        if (!options.bypassStaffBridge()
                && RoseChat.getInstance().getStaffService() != null
                && !RoseChat.getInstance().getStaffService()
                        .allowChannelDispatch(message, this.getId(), direction))
            return;

        if (direction == MessageDirection.PLAYER_TO_SERVER && options.playerChatOrigin()) {
            RoseChat.getInstance().observePlayerChat(this, options, message);
        }

        // Use the format provided in the options if found, or use the "chat" format in the channel settings.
        String format = options.format() != null ? options.format() : this.getSettings().getFormats().get("chat");

        // Send the message to the console if it should be sent in chat.
        if (!localOnly)
            this.sendToConsole(message, direction, format, options.discordId());

        // Send the message to the person who sent it.
        this.sendToPlayer(message, message.getSender(), direction, format, options.discordId(),
                this.pendingPrivateChat(options, message, direction), false, options.playerChatOrigin());

        // Disable spam filter for further messages.
        rules.ignoreMessageLogging();

        if (!localOnly) {
            this.publishToOutboundBridge(message, direction, format);
            this.sendToDiscord(message, direction);
            this.sendToBungee(message, direction);
        }

        // Send to all visible anywhere recipients.
        if (this.visibleAnywhere) {
           this.sendToVisibleAnywhere(message, direction, format, options);
        } else {
            this.sendToChannelMembers(message, direction, format, options);
        }
    }

    /**
     * Only a provider opting in on its own private channel instance receives this signal.
     * This is not a broadcast event, Discord bridge, or evidence of the complete audience.
     */
    protected boolean requiresPrivateLocalOnly() {
        return false;
    }

    public final boolean forcesPrivateLocalDelivery() {
        return this.requiresPrivateLocalOnly();
    }

    public final boolean hasPrivateClassification() {
        var staff = RoseChat.getInstance().getStaffService();
        return staff != null && staff.classifyChannel(this.getId()) == ChannelClassification.PRIVATE;
    }

    protected boolean observesAcceptedPrivateChat() {
        return false;
    }

    /**
     * Called at most once, after the sender's local echo passes delivery and parse cancellation.
     * Runs on the chat worker. Do not block or access main-thread-only server APIs.
     */
    protected void onAcceptedPrivateChat(AcceptedPrivateChat message) {
        // Opt-in providers only.
    }

    /**
     * Capture private routing on the chat worker immediately before sender rendering.
     * Return null if the provider cannot safely prepare the complete routing snapshot.
     * A prepared action is invoked only after the sender echo survives both parse events.
     */
    protected java.util.function.Supplier<Runnable> capturePrivateChatAdmission(AcceptedPrivateChat message) {
        return () -> this.prepareAcceptedPrivateChat(message);
    }

    /**
     * Same private acceptance gate, additionally supplying the exact sender echo's visible text.
     * No hover, click action, serialized JSON or non-sender render is passed to the provider.
     */
    protected Supplier<Consumer<String>> captureRenderedPrivateChatAdmission(AcceptedPrivateChat message) {
        var previous = this.capturePrivateChatAdmission(message);
        return previous == null ? null : () -> {
            var prepared = previous.get();
            return prepared == null ? null : ignored -> prepared.run();
        };
    }

    protected Runnable prepareAcceptedPrivateChat(AcceptedPrivateChat message) {
        return () -> this.onAcceptedPrivateChat(message);
    }

    public record AcceptedPrivateChat(UUID messageId, UUID senderId, String text) {
        @Override
        public String toString() {
            return "AcceptedPrivateChat([redacted])";
        }
    }

    private record PendingPrivateChat(AcceptedPrivateChat message, Supplier<Consumer<String>> preparation) {}

    static boolean supportsPrivateAcceptSignal(MessageDirection direction, boolean playerOrigin,
                                                boolean json, boolean staffBypass, boolean rulesBypass,
                                                ChannelClassification classification) {
        return direction == MessageDirection.PLAYER_TO_SERVER && playerOrigin && !json
                && !staffBypass && !rulesBypass && classification == ChannelClassification.PRIVATE;
    }

    private PendingPrivateChat pendingPrivateChat(ChannelMessageOptions options, RoseMessage message,
                                                   MessageDirection direction) {
        try {
            var staff = RoseChat.getInstance().getStaffService();
            if (!this.observesAcceptedPrivateChat() || !message.getSender().isPlayer() || staff == null
                    || !supportsPrivateAcceptSignal(direction, options.playerChatOrigin(), options.isJson(),
                            options.bypassStaffBridge(), options.bypassMessageRules(), staff.classifyChannel(this.getId())))
                return null;
            UUID eventId = message.getUUID();
            UUID senderId = message.getSender().getUUID();
            String text = message.getPlayerInput();
            if (eventId == null || senderId == null || text == null || text.isBlank())
                return null;
            var accepted = new AcceptedPrivateChat(eventId, senderId, text);
            var preparation = this.captureRenderedPrivateChatAdmission(accepted);
            return preparation == null ? null : new PendingPrivateChat(accepted, preparation);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static String canonicalRender(MessageContents contents) {
        try {
            return contents.build(ChatComposer.json());
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private Consumer<String> preparePrivateChat(PendingPrivateChat pending) {
        if (pending == null) return null;
        try {
            var staff = RoseChat.getInstance().getStaffService();
            return staff != null && staff.classifyChannel(this.getId()) == ChannelClassification.PRIVATE
                    ? pending.preparation().get() : null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private void notifyPrivateChatAccepted(Consumer<String> action, MessageContents visibleEcho) {
        try {
            var staff = RoseChat.getInstance().getStaffService();
            if (staff != null && staff.classifyChannel(this.getId()) == ChannelClassification.PRIVATE) {
                String line = visibleEcho.build(ChatComposer.plain());
                if (line != null && !line.isBlank())
                    action.accept(line);
            }
        } catch (RuntimeException ignored) {
            // A private integration cannot interrupt Minecraft chat or log its content.
        }
    }

    private void sendDiscordAfterPreflight(ChannelMessageOptions options) {
        RoseChat plugin = RoseChat.getInstance();
        RoseMessage message = options.wrapper();
        var staff = plugin.getStaffService();
        if (options.bypassStaffBridge() || staff == null) {
            this.send(options, message, MessageDirection.DISCORD_TO_MINECRAFT, new MessageRules());
            return;
        }
        String input = message.getPlayerInput() == null ? options.message() : message.getPlayerInput();
        long revision = staff.moderationRevision();
        staff.allowDiscordPreflight(message.getSender(), this.getId(), input).thenAccept(allowed -> {
            if (!allowed || !plugin.isEnabled())
                return;
            // Recipient enumeration and console events belong to the server thread.
            // Per-recipient parsing retains its existing internal worker dispatch.
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (plugin.isEnabled() && plugin.getStaffService() == staff
                        && staff.moderationRevision() == revision)
                    this.send(options, message, MessageDirection.DISCORD_TO_MINECRAFT, new MessageRules());
            });
        });
    }

    private boolean passesStaffPreflight(ChannelMessageOptions options, RoseMessage message) {
        String input = message.getPlayerInput() == null ? options.message() : message.getPlayerInput();
        return options.bypassStaffBridge()
                || RoseChat.getInstance().getStaffService() == null
                || RoseChat.getInstance().getStaffService().allowChannelPreflight(
                        message.getSender(), this.getId(), input);
    }

    // Send String Functions

    /**
     * Directly sends a string to the connected servers.
     * @param message The message to send.
     */
    private void sendStringToServers(String message) {
        RoseChatAPI api = RoseChatAPI.getInstance();

        for (String server : this.servers)
            api.getBungeeManager().sendChannelMessage(new RosePlayer("", ""), server, this.getId(), null, false, message);
    }

    /**
     * Directly sends a string to visible-anywhere recipients.
     * @param message The message to send.
     */
    private void sendStringToVisibleAnywhere(String message) {
        // We have to assume this should be directed at all players, as no sender could be provided.
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!player.hasPermission("rosechat.channel." + this.getId()))
                continue;

            player.sendMessage(message);
        }
    }

    /**
     * Directly sends a string to players in the worlds.
     * @param message The message to send.
     */
    private void sendStringToWorlds(String message) {
        for (String worldStr : this.worlds) {
            World world = Bukkit.getWorld(worldStr);
            if (world == null)
                continue;

            for (Player player : world.getPlayers()) {
                if (!player.hasPermission("rosechat.channel." + this.getId()))
                    continue;

                player.sendMessage(message);
            }
        }
    }

    /**
     * Directly sends a string to channel members.
     * @param message The message to send.
     */
    private void sendStringToMembers(String message) {
        for (UUID uuid : this.members) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null)
                player.sendMessage(message);
        }
    }

    /**
     * Generic function for when a player leaves a team.
     * This finds the new channel and adds the player to it.
     */
    public void onTeamLeaveGeneric(UUID uuid) {
        Player player = Bukkit.getPlayer(uuid);
        if (player == null)
            return;

        RosePlayer rosePlayer = new RosePlayer(player);
        Channel currentChannel = rosePlayer.getChannel();
        if (currentChannel != this)
            return;

        Channel channel = rosePlayer.findChannel();
        boolean success = rosePlayer.switchChannel(channel);

        if (!success)
            return;

        String joinMessage = channel.getSettings().getFormats().get("join-message");
        if (joinMessage != null)
            rosePlayer.send(RoseChatAPI.getInstance().parse(rosePlayer, rosePlayer, joinMessage));
        else
            rosePlayer.sendLocaleMessage("command-channel-joined",
                    StringPlaceholders.of("id", channel.getId()));
    }

    @Override
    public List<UUID> getMembers() {
        return this.members;
    }

    @Override
    public String getId() {
        return this.id;
    }

    @Override
    public List<String> getServers() {
        return this.servers;
    }

    @Override
    public boolean canJoinByCommand(RosePlayer player) {
        return player.hasPermission("rosechat.channelbypass")
                || (player.hasPermission("rosechat.channel." + this.getId()) && this.joinable && this.getJoinCondition(player));
    }

    @Override
    public StringPlaceholders.Builder getInfoPlaceholders() {
        LocaleManager localeManager = RoseChatAPI.getInstance().getLocaleManager();
        String trueValue = localeManager.getLocaleMessage("command-chat-info-true");
        String falseValue = localeManager.getLocaleMessage("command-chat-info-false");
        String nullValue = localeManager.getLocaleMessage("command-chat-info-none");

        return super.getInfoPlaceholders()
                .add("radius", this.radius == -1 ? nullValue : this.radius)
                .add("discord", this.getSettings().getDiscord() == null ? nullValue : this.getSettings().getDiscord())
                .add("auto-join", this.autoJoin ? trueValue : falseValue)
                .add("visible-anywhere", this.visibleAnywhere ? trueValue : falseValue)
                .add("joinable", this.joinable ? trueValue : falseValue)
                .add("keep-format", this.keepFormatOverBungee ? trueValue : falseValue)
                .add("worlds", this.worlds.isEmpty() ? nullValue : this.worlds.toString())
                .add("servers", this.servers.isEmpty() ? nullValue : this.servers.toString());
    }

}
