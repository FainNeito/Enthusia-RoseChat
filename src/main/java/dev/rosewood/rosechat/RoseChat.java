package dev.rosewood.rosechat;

import dev.rosewood.rosechat.api.RoseChatAPI;
import dev.rosewood.rosechat.api.chatbridge.LegacyDiscordChatSuppression;
import dev.rosewood.rosechat.api.chatbridge.OutboundChatBridgeCoordinator;
import dev.rosewood.rosechat.api.chatbridge.OutboundChatBridgeRuntime;
import dev.rosewood.rosechat.api.chatbridge.OutboundChatRenderBridgeCoordinator;
import dev.rosewood.rosechat.api.chatbridge.OutboundChatRenderBridgeRuntime;
import dev.rosewood.rosechat.api.staff.RoseChatStaffService;
import dev.rosewood.rosechat.chat.log.ConsoleMessageLog;
import dev.rosewood.rosechat.chat.task.ChatLogTask;
import dev.rosewood.rosechat.config.Settings;
import dev.rosewood.rosechat.hook.RoseChatPlaceholderExpansion;
import dev.rosewood.rosechat.hook.channel.bentobox.BentoBoxChannelProvider;
import dev.rosewood.rosechat.hook.channel.fabledskyblock.FabledSkyblockChannelProvider;
import dev.rosewood.rosechat.hook.channel.factionsuuid.FactionsUUIDChannelProvider;
import dev.rosewood.rosechat.hook.channel.husktowns.HuskTownsChannelProvider;
import dev.rosewood.rosechat.hook.channel.kingdomsx.KingdomsXChannelProvider;
import dev.rosewood.rosechat.hook.channel.marriagemaster.MarriageMasterChannelProvider;
import dev.rosewood.rosechat.hook.channel.mcmmo.McMMOChannelProvider;
import dev.rosewood.rosechat.hook.channel.rosechat.RoseChatChannelProvider;
import dev.rosewood.rosechat.hook.channel.simpleclans.SimpleClansChannelProvider;
import dev.rosewood.rosechat.hook.channel.superiorskyblock.SuperiorSkyblockChannelProvider;
import dev.rosewood.rosechat.hook.channel.towny.TownyChannelProvider;
import dev.rosewood.rosechat.hook.channel.worldguard.WorldGuardChannelProvider;
import dev.rosewood.rosechat.hook.discord.DiscordChatProvider;
import dev.rosewood.rosechat.hook.discord.DiscordSRVProvider;
import dev.rosewood.rosechat.hook.nickname.EssentialsHook;
import dev.rosewood.rosechat.hook.nickname.NicknameProvider;
import dev.rosewood.rosechat.listener.packet.AdventurePacketListener;
import dev.rosewood.rosechat.listener.BungeeListener;
import dev.rosewood.rosechat.listener.ChatListener;
import dev.rosewood.rosechat.listener.DiscordSRVListener;
import dev.rosewood.rosechat.listener.packet.BungeePacketListener;
import dev.rosewood.rosechat.listener.PlayerListener;
import dev.rosewood.rosechat.listener.SidedSignListener;
import dev.rosewood.rosechat.listener.SignListener;
import dev.rosewood.rosechat.listener.packet.PacketListener;
import dev.rosewood.rosechat.manager.BungeeManager;
import dev.rosewood.rosechat.manager.ChannelManager;
import dev.rosewood.rosechat.manager.CommandManager;
import dev.rosewood.rosechat.manager.DataManager;
import dev.rosewood.rosechat.manager.DiscordEmojiManager;
import dev.rosewood.rosechat.manager.FilterManager;
import dev.rosewood.rosechat.manager.GroupManager;
import dev.rosewood.rosechat.manager.JoinMessageManager;
import dev.rosewood.rosechat.manager.LeaveMessageManager;
import dev.rosewood.rosechat.manager.LocaleManager;
import dev.rosewood.rosechat.manager.PlaceholderManager;
import dev.rosewood.rosechat.manager.PlayerDataManager;
import dev.rosewood.rosechat.message.tokenizer.filter.HeldItemTokenizer;
import dev.rosewood.rosechat.moderation.ai.AiModerationManager;
import dev.rosewood.rosechat.staff.RoseChatStaffServiceImpl;
import dev.rosewood.rosechat.shadow.ShadowCapture;
import dev.rosewood.rosechat.chat.channel.Channel;
import dev.rosewood.rosechat.chat.channel.ChannelMessageOptions;
import dev.rosewood.rosechat.message.RoseMessage;
import dev.rosewood.rosechat.hook.channel.rosechat.RoseChatChannel;
import dev.rosewood.rosechat.api.staff.ChannelClassification;
import dev.rosewood.rosegarden.RosePlugin;
import dev.rosewood.rosegarden.config.SettingHolder;
import dev.rosewood.rosegarden.hook.PlaceholderAPIHook;
import dev.rosewood.rosegarden.manager.Manager;
import dev.rosewood.rosegarden.utils.NMSUtil;
import github.scarsz.discordsrv.DiscordSRV;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.milkbowl.vault.permission.Permission;
import org.bukkit.Bukkit;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;

public class RoseChat extends RosePlugin {

    public static final ExecutorService MESSAGE_THREAD_POOL = Executors.newCachedThreadPool();
    private static RoseChat instance;
    private Permission vault;
    private DiscordChatProvider discord;
    private NicknameProvider nicknameProvider;
    private ChatListener chatListener;
    private ConsoleMessageLog consoleLog;
    private ChatLogTask chatLogTask;
    private RoseChatStaffServiceImpl staffService;
    private AiModerationManager aiModerationManager;
    private volatile ShadowCapture shadowCapture;
    private final LegacyDiscordChatSuppression legacyDiscordChatSuppression =
            new LegacyDiscordChatSuppression();
    private final OutboundChatBridgeCoordinator outboundChatBridgeCoordinator = new OutboundChatBridgeCoordinator();
    private final OutboundChatBridgeRuntime outboundChatBridgeRuntime = new OutboundChatBridgeRuntime(this.outboundChatBridgeCoordinator);
    private final OutboundChatRenderBridgeCoordinator outboundChatRenderBridgeCoordinator =
            new OutboundChatRenderBridgeCoordinator();
    private final OutboundChatRenderBridgeRuntime outboundChatRenderBridgeRuntime =
            new OutboundChatRenderBridgeRuntime(this.outboundChatRenderBridgeCoordinator);

    public RoseChat() {
        super(-1, 5608,
                DataManager.class,
                LocaleManager.class,
                CommandManager.class);
        instance = this;
    }

    @Override
    public void enable() {
        if (NMSUtil.getVersionNumber() < 18) {
            LocaleManager localeManager = RoseChatAPI.getInstance().getLocaleManager();
            localeManager.sendCustomMessage(Bukkit.getConsoleSender(),
                    localeManager.getLocaleMessage("prefix") +
                    "&eThe [item] placeholder is not supported on this Minecraft version.");
        }

        PluginManager pluginManager = Bukkit.getPluginManager();
        this.initHooks(pluginManager);

        // Register Listeners
        pluginManager.registerEvents(new PlayerListener(this), this);

        if (NMSUtil.getVersionNumber() >= 20) {
            pluginManager.registerEvents(new SidedSignListener(this), this);
        } else {
            pluginManager.registerEvents(new SignListener(this), this);
        }

        this.getServer().getMessenger().registerOutgoingPluginChannel(this, "BungeeCord");
        this.getServer().getMessenger().registerIncomingPluginChannel(this, "BungeeCord",
                new BungeeListener(this));

        this.staffService = new RoseChatStaffServiceImpl(this);
        this.getServer().getServicesManager().register(
                RoseChatStaffService.class,
                this.staffService,
                this,
                ServicePriority.Normal
        );

        this.aiModerationManager = new AiModerationManager(this);
        pluginManager.registerEvents(this.aiModerationManager, this);

        try {
            this.shadowCapture = ShadowCapture.openPrivateFile(this.getDataFolder().toPath(),
                    metrics -> this.getLogger().info("Public chat shadow: " + metrics));
        } catch (IOException | RuntimeException failure) {
            this.getLogger().warning("Public chat shadow collection unavailable; normal chat unchanged.");
        }

        new HeldItemTokenizer();
    }

    @Override
    public void reload() {
        super.reload();

        // Unregister and register the chat event for a configurable priority.
        try {
            EventPriority priority = Settings.CHAT_EVENT_PRIORITY.get();
            if (this.chatListener != null) {
                HandlerList.unregisterAll(this.chatListener);
            } else {
                this.chatListener = new ChatListener();
            }

            Bukkit.getPluginManager().registerEvent(AsyncPlayerChatEvent.class, chatListener, priority,
                    (listener, event) -> {
                        if (event instanceof AsyncPlayerChatEvent chatEvent) {
                            this.chatListener = (ChatListener) listener;
                            this.chatListener.onChat(chatEvent);
                        }
                    }, this, true);
        } catch (IllegalArgumentException e) {
            LocaleManager localeManager = RoseChatAPI.getInstance().getLocaleManager();
            localeManager.sendCustomMessage(Bukkit.getConsoleSender(),
                    localeManager.getLocaleMessage("prefix") +
                    "&eThe chat-event-priority is not a valid EventPriority");
        }

        // Unregister and register the packet event for a configurable priority.
        PluginManager pluginManager = Bukkit.getPluginManager();
        if (pluginManager.isPluginEnabled("ProtocolLib") && NMSUtil.getVersionNumber() >= 17) {
            PacketListener<?> packetListener = NMSUtil.isPaper() ? new AdventurePacketListener(this) : new BungeePacketListener(this);
            packetListener.removeListeners();

            // Only add the listener if deleting messages is enabled.
            if (Settings.ENABLE_DELETING_MESSAGES.get())
                packetListener.addListener();
        }

        this.registerChannelHooks(pluginManager);

        if (Settings.SAVE_CHAT_LOG_TO_FILE.get()) {
            if (this.consoleLog != null && this.chatLogTask != null)
                this.chatLogTask.save();

            try {
                this.consoleLog = new ConsoleMessageLog();
                this.chatLogTask = new ChatLogTask(this, this.consoleLog);
            } catch (IOException e) {
                e.printStackTrace();
                Bukkit.getLogger().warning("An error occurred while creating a chat log.");
            }
        }

        if (this.aiModerationManager != null)
            this.aiModerationManager.reload();
    }

    @Override
    public void disable() {
        ShadowCapture capture = this.shadowCapture;
        this.shadowCapture = null;
        if (capture != null) {
            try {
                capture.close();
            } catch (IOException | RuntimeException failure) {
                this.getLogger().warning("Shadow collection shutdown incomplete; do not remove its spool lock.");
            }
        }
        this.legacyDiscordChatSuppression.close();
        this.outboundChatRenderBridgeCoordinator.close();
        this.outboundChatBridgeCoordinator.close();

        if (this.aiModerationManager != null) {
            this.aiModerationManager.close();
            this.aiModerationManager = null;
        }

        if (this.staffService != null) {
            this.getServer().getServicesManager().unregister(RoseChatStaffService.class, this.staffService);
            this.staffService.close();
            this.staffService = null;
        }

        this.getServer().getMessenger().unregisterOutgoingPluginChannel(this);
        this.getServer().getMessenger().unregisterIncomingPluginChannel(this);

        if (this.chatLogTask != null)
            this.chatLogTask.save();
    }

    /** Called after normal rules and Staff dispatch authorize player-origin public chat. */
    public void observePlayerChat(Channel channel, ChannelMessageOptions options, RoseMessage message) {
        ShadowCapture capture = this.shadowCapture;
        var staff = this.staffService;
        if (capture == null || staff == null || channel == null || options == null || message == null) {
            return;
        }
        try {
            if (!(channel instanceof RoseChatChannel roseChannel) || !roseChannel.isShadowPublicChannel()
                    || !capture.acceptsChannel(channel.getId()) || staff.getBridgeOwner().isEmpty()
                    || !channel.getId().equals(staff.getGlobalChannel())
                    || staff.classifyChannel(channel.getId()) != ChannelClassification.PUBLIC
                    || !options.playerChatOrigin() || options.sender() == null || !options.sender().isPlayer()
                    || options.wrapper() != null || options.messageId() != null
                    || options.bypassStaffBridge() || options.bypassMessageRules() || options.isJson()) {
                return;
            }
            // The Staff visibility service is optional for normal chat, but mandatory for collection.
            // Resolve via its public Bukkit service registration to avoid a hard dependency cycle.
            var services = Bukkit.getServicesManager();
            var visibilityType = services.getKnownServices().stream()
                    .filter(type -> type.getName().equals("net.enthusia.staff.paper.api.StaffVisibilityService"))
                    .findFirst().orElse(null);
            if (visibilityType == null) {
                return;
            }
            var registration = services.getRegistration(visibilityType);
            if (registration == null || !registration.getPlugin().getName().equals("EnthusiaStaff")
                    || !Boolean.FALSE.equals(visibilityType.getMethod("isVanished", java.util.UUID.class)
                            .invoke(registration.getProvider(), options.sender().getUUID()))) {
                return;
            }
            capture.offer(options.sender().getUUID(), options.sender().getRealName(), message.getPlayerInput());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            // A collection failure must not affect ordinary chat.
        }
    }

    public ShadowCapture.Metrics getShadowCaptureMetrics() {
        ShadowCapture capture = this.shadowCapture;
        return capture == null ? null : capture.metrics();
    }

    @Override
    protected List<Class<? extends Manager>> getManagerLoadPriority() {
        return Arrays.asList(
                ChannelManager.class,
                FilterManager.class,
                PlaceholderManager.class,
                JoinMessageManager.class,
                LeaveMessageManager.class,
                PlayerDataManager.class,
                GroupManager.class,
                DiscordEmojiManager.class,
                BungeeManager.class
        );
    }

    private void initHooks(PluginManager pluginManager) {
        LocaleManager localeManager = this.getManager(LocaleManager.class);

        if (pluginManager.getPlugin("Vault") != null) {
            RegisteredServiceProvider<Permission> provider = this.getServer().getServicesManager()
                    .getRegistration(Permission.class);
            if (provider != null && provider.getProvider().hasGroupSupport())
                this.vault = provider.getProvider();
        } else {
            localeManager.sendCustomMessage(Bukkit.getConsoleSender(),
                    localeManager.getLocaleMessage("prefix") +
                    "&eVault was not found! Group placeholders will be disabled.");
        }

        if (!PlaceholderAPIHook.enabled())
            localeManager.sendCustomMessage(Bukkit.getConsoleSender(),
                    localeManager.getLocaleMessage("prefix") +
                    "&ePlaceholderAPI was not found! Only RoseChat placeholders will work.");
        else new RoseChatPlaceholderExpansion().register();

        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (pluginManager.isPluginEnabled("DiscordSRV")) {
                this.discord = new DiscordSRVProvider();
                DiscordSRVListener discordListener = new DiscordSRVListener();
                DiscordSRV.api.subscribe(discordListener);
                DiscordSRV.getPlugin().getJda().addEventListener(discordListener);
            }
        }, 90L);

        if (pluginManager.isPluginEnabled("Essentials"))
            this.nicknameProvider = new EssentialsHook();
    }

    public void registerChannelHooks(PluginManager pluginManager) {
        new RoseChatChannelProvider().register();

        if (pluginManager.getPlugin("Towny") != null)
            new TownyChannelProvider().register();

        if (pluginManager.getPlugin("mcMMO") != null)
            new McMMOChannelProvider().register();

        if (pluginManager.getPlugin("WorldGuard") != null)
            new WorldGuardChannelProvider().register();

        if (pluginManager.getPlugin("SimpleClans") != null)
            new SimpleClansChannelProvider().register();

        if (pluginManager.getPlugin("Factions") != null)
            new FactionsUUIDChannelProvider().register();

        if (pluginManager.getPlugin("Kingdoms") != null)
            new KingdomsXChannelProvider().register();

        if (pluginManager.getPlugin("BentoBox") != null)
            new BentoBoxChannelProvider().register();

        if (pluginManager.getPlugin("SuperiorSkyblock2") != null)
            new SuperiorSkyblockChannelProvider().register();

        if (pluginManager.getPlugin("FabledSkyblock") != null)
            new FabledSkyblockChannelProvider().register();

        if (pluginManager.getPlugin("MarriageMaster") != null)
            new MarriageMasterChannelProvider().register();

        if (pluginManager.getPlugin("HuskTowns") != null)
            new HuskTownsChannelProvider().register();

        // LumaGuilds 3.x owns and registers its RoseChat ChannelProvider after RoseChat enables.
        // Keeping a second provider here couples RoseChat to LumaGuilds internals and can race or
        // overwrite the provider during plugin enable/reload.
    }

    public Permission getVault() {
        return this.vault;
    }

    public DiscordChatProvider getDiscord() {
        return this.discord;
    }

    public NicknameProvider getNicknameProvider() {
        return this.nicknameProvider;
    }

    public ConsoleMessageLog getConsoleLog() {
        return this.consoleLog;
    }

    public RoseChatStaffServiceImpl getStaffService() {
        return this.staffService;
    }

    public AiModerationManager getAiModerationManager() {
        return this.aiModerationManager;
    }

    public LegacyDiscordChatSuppression getLegacyDiscordChatSuppression() {
        return this.legacyDiscordChatSuppression;
    }

    public OutboundChatBridgeCoordinator getOutboundChatBridgeCoordinator() {
        return this.outboundChatBridgeCoordinator;
    }

    public OutboundChatBridgeRuntime getOutboundChatBridgeRuntime() {
        return this.outboundChatBridgeRuntime;
    }

    public OutboundChatRenderBridgeCoordinator getOutboundChatRenderBridgeCoordinator() {
        return this.outboundChatRenderBridgeCoordinator;
    }

    public OutboundChatRenderBridgeRuntime getOutboundChatRenderBridgeRuntime() {
        return this.outboundChatRenderBridgeRuntime;
    }

    @Override
    protected SettingHolder getRoseConfigSettingHolder() {
        return Settings.INSTANCE;
    }

    @Override
    protected String[] getRoseConfigHeader() {
        return new String[] {
                "     __________                    _________  __            __   ",
                "     \\______   \\ ____  ______ ____ \\_   ___ \\|  |__ _____ _/  |_ ",
                "      |       _//  _ \\/  ___// __ \\/    \\  \\/|  |  \\\\__  \\\\   __\\",
                "      |    |   (  <_> )___ \\\\  ___/\\     \\___|   Y  \\/ __ \\|  |  ",
                "      |____|_  /\\____/____  >\\___  >\\______  /___|  (____  /__|  ",
                "             \\/           \\/     \\/        \\/     \\/     \\/      ",
                ""
        };
    }

    public static RoseChat getInstance() {
        return instance;
    }
}
