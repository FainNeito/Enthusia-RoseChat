package dev.rosewood.rosechat.command.command;

import dev.rosewood.rosechat.command.RoseChatCommand;
import dev.rosewood.rosechat.message.RosePlayer;
import dev.rosewood.rosechat.staff.PresencePreference;
import dev.rosewood.rosegarden.RosePlugin;
import dev.rosewood.rosegarden.command.framework.ArgumentsDefinition;
import dev.rosewood.rosegarden.command.framework.CommandContext;
import dev.rosewood.rosegarden.command.framework.CommandInfo;
import dev.rosewood.rosegarden.command.framework.annotation.RoseExecutable;

public final class JoinMessageCommand extends RoseChatCommand {

    public JoinMessageCommand(RosePlugin rosePlugin) {
        super(rosePlugin);
    }

    @Override
    protected CommandInfo createCommandInfo() {
        return CommandInfo.builder("joinmsg")
                .descriptionKey("command-joinmsg-description")
                .permission("rosechat.joinmsg")
                .playerOnly(true)
                .arguments(ArgumentsDefinition.builder().requiredSub("action", new Toggle(this.rosePlugin), new Quiet(this.rosePlugin)))
                .build();
    }

    public static final class Quiet extends RoseChatCommand {

        public Quiet(RosePlugin rosePlugin) {
            super(rosePlugin);
        }

        @Override
        protected CommandInfo createCommandInfo() {
            return CommandInfo.builder("quiet").playerOnly(true).build();
        }

        @RoseExecutable
        public void execute(CommandContext context) {
            RosePlayer player = new RosePlayer(context.getSender());
            boolean quiet = PresencePreference.toggleQuiet(player.asPlayer().getPersistentDataContainer());
            player.sendLocaleMessage(quiet ? "command-joinmsg-quiet" : "command-joinmsg-announced");
        }
    }

    public static final class Toggle extends RoseChatCommand {

        public Toggle(RosePlugin rosePlugin) {
            super(rosePlugin);
        }

        @Override
        protected CommandInfo createCommandInfo() {
            return CommandInfo.builder("toggle").playerOnly(true).build();
        }

        @RoseExecutable
        public void execute(CommandContext context) {
            RosePlayer player = new RosePlayer(context.getSender());
            boolean hidden = PresencePreference.toggle(player.asPlayer().getPersistentDataContainer());
            player.sendLocaleMessage(hidden ? "command-joinmsg-hidden" : "command-joinmsg-visible");
        }
    }
}
