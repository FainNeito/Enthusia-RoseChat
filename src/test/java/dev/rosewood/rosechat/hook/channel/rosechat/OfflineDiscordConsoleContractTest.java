package dev.rosewood.rosechat.hook.channel.rosechat;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class OfflineDiscordConsoleContractTest {

    @Test
    void movesOfflineDiscordPlaceholderParsingOffThreadAndReturnsForConsoleEvents() throws IOException {
        String source = Files.readString(Path.of(
                "src/main/java/dev/rosewood/rosechat/hook/channel/rosechat/RoseChatChannel.java"));
        String consolePath = source.substring(source.indexOf("private void sendToConsole("),
                source.indexOf("private void sendToConsole(") + 3200);
        int asyncDispatch = consolePath.indexOf("RoseChat.MESSAGE_THREAD_POOL.execute");
        assertTrue(asyncDispatch > 0);
        assertTrue(consolePath.substring(0, asyncDispatch).contains("message.getSender().isOffline()"));
        int offlineParse = consolePath.indexOf("message.parseMessageFromDiscord(", asyncDispatch);
        int syncDispatch = consolePath.indexOf("Bukkit.getScheduler().runTask", offlineParse);
        assertTrue(offlineParse > asyncDispatch && syncDispatch > offlineParse);
        assertTrue(consolePath.indexOf("this.finishConsoleMessage(", syncDispatch) > syncDispatch);
        assertTrue(consolePath.indexOf("new PostParseMessageEvent", syncDispatch) > syncDispatch);
    }
}
