package dev.rosewood.rosechat.command.command;

import dev.rosewood.rosechat.command.RoseChatCommand;
import dev.rosewood.rosechat.message.RosePlayer;
import dev.rosewood.rosegarden.RosePlugin;
import dev.rosewood.rosegarden.command.framework.CommandContext;
import dev.rosewood.rosegarden.command.framework.CommandInfo;
import dev.rosewood.rosegarden.command.framework.annotation.RoseExecutable;

public final class PingsCommand extends RoseChatCommand {
    public PingsCommand(RosePlugin rosePlugin) {
        super(rosePlugin);
    }

    @Override
    protected CommandInfo createCommandInfo() {
        return CommandInfo.builder("pings").permission("rosechat.pings").playerOnly(true).build();
    }

    @RoseExecutable
    public void execute(CommandContext context) {
        var data = new RosePlayer(context.getSender()).getPlayerData();
        if (data == null)
            return;
        data.setTagSounds(!data.hasTagSounds());
        data.save();
        context.getSender().sendMessage(data.hasTagSounds()
                ? "§6Mention pings §aenabled." : "§6Mention pings §cdisabled.");
    }
}
