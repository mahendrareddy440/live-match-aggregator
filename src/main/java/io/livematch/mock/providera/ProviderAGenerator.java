package io.livematch.mock.providera;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Component;

import java.util.List;

/** Entry point for the {@code provider-a} profile: replay the configured scenario once, then exit. */
@Component
public class ProviderAGenerator implements CommandLineRunner {

    private final ProviderAProperties properties;
    private final ObjectMapper mapper;
    private final ApplicationContext context;

    public ProviderAGenerator(ProviderAProperties properties, ObjectMapper mapper, ApplicationContext context) {
        this.properties = properties;
        this.mapper = mapper;
        this.context = context;
    }

    @Override
    public void run(String... args) throws Exception {
        PushScenarioRunner runner = new PushScenarioRunner(mapper, properties.maxAttempts(), properties.stepDelayMs());
        List<PushScenarioRunner.StepResult> results = runner.run(runner.load(properties.scenario()), properties.webhookUrl());
        boolean allDelivered = results.stream().allMatch(r -> r.httpStatus() >= 200 && r.httpStatus() < 300);
        if (properties.exitOnFinish()) {
            int code = allDelivered ? 0 : 1;
            System.exit(SpringApplication.exit(context, () -> code));
        }
    }
}
