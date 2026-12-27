package io.github.todosievnikolay.signalferry;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class SignalFerryApplication {

    public static void main(String[] args) {
        SpringApplication application = new SpringApplication(SignalFerryApplication.class);
        // only here, because a test must not end the whole process
        application.addInitializers(QuickExit::addTo);
        application.run(args);
    }
}
