package de.throughput.ircbot.handler;

import de.throughput.ircbot.api.Command;
import de.throughput.ircbot.api.CommandEvent;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.pircbotx.hooks.events.MessageEvent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class NewsCommandHandlerTest {

    private NewsBriefingService briefingService;
    private NewsCommandHandler handler;

    @BeforeEach
    void setUp() {
        briefingService = mock(NewsBriefingService.class);
        handler = new NewsCommandHandler(briefingService);
    }

    @Test
    void registersOnlyNewsCommand() {
        assertThat(handler.getCommands()).containsExactly(new Command("news", ""));
    }

    @Test
    void sendsEachBriefingItemOnItsOwnLineForTopic() {
        CommandEvent command = commandEvent("news", Optional.of("health"));
        when(briefingService.getBriefing(Optional.of("health"))).thenReturn(List.of("First item.", "Second item."));

        assertThat(handler.onCommand(command)).isTrue();

        verify(briefingService).getBriefing(Optional.of("health"));
        verify(command.getEvent().getChannel().send()).message("First item.");
        verify(command.getEvent().getChannel().send()).message("Second item.");
    }

    @Test
    void requestsDefaultBriefingWithoutTopic() {
        CommandEvent command = commandEvent("news", Optional.empty());
        when(briefingService.getBriefing(Optional.empty())).thenReturn(List.of("Default briefing."));

        assertThat(handler.onCommand(command)).isTrue();

        verify(briefingService).getBriefing(Optional.empty());
        verify(command.getEvent().getChannel().send()).message("Default briefing.");
    }

    @Test
    void ignoresRemovedGoodNewsCommand() {
        assertThat(handler.onCommand(commandEvent("goodnews", Optional.empty()))).isFalse();

        verifyNoNewsWasRequested();
    }

    @Test
    void ignoresUnknownCommands() {
        assertThat(handler.onCommand(commandEvent("unrelated", Optional.empty()))).isFalse();

        verifyNoNewsWasRequested();
    }

    private void verifyNoNewsWasRequested() {
        verifyNoInteractions(briefingService);
    }

    private static CommandEvent commandEvent(String commandName, Optional<String> argument) {
        MessageEvent event = mock(MessageEvent.class, RETURNS_DEEP_STUBS);
        return new CommandEvent(event, new Command(commandName, ""), "!", argument);
    }
}
