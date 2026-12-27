package io.github.todosievnikolay.signalferry;

import java.util.List;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class SignalFerryApplication {

    /** With this argument the program ends before it has begun, see scripts/update.sh. */
    private static final String REHEARSAL = "--rehearsal";

    public static void main(String[] args) {
        if (List.of(args).contains(REHEARSAL)) {
            return;
        }
        SpringApplication application = new SpringApplication(SignalFerryApplication.class);
        // only here, because a test must not end the whole process
        QuickExit.addTo(application);
        application.run(args);
    }
}
