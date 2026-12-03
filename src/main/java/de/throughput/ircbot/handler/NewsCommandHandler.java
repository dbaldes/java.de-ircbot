package de.throughput.ircbot.handler;

import de.throughput.ircbot.api.Command;
import de.throughput.ircbot.api.CommandEvent;
import de.throughput.ircbot.api.CommandHandler;
import org.springframework.stereotype.Component;

import java.util.Set;

@Component
public class NewsCommandHandler implements CommandHandler {

    private static final Command CMD_NEWS = new Command("news", "news [topic] - show up to three recent developments, why they matter, and their sources");

    private final NewsBriefingService briefingService;

    public NewsCommandHandler(NewsBriefingService briefingService) {
        this.briefingService = briefingService;
    }

    @Override
    public Set<Command> getCommands() {
        return Set.of(CMD_NEWS);
    }

    @Override
    public boolean onCommand(CommandEvent command) {
        if (!CMD_NEWS.equals(command.getCommand())) {
            return false;
        }

        for (String line : briefingService.getBriefing(command.getArgLine())) {
            command.getEvent().getChannel().send().message(line);
        }
        return true;
    }
}
