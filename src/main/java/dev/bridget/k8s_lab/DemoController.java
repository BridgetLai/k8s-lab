package dev.bridget.k8s_lab;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
public class DemoController {

    private final String greeting;

    public DemoController(@Value("${demo.greeting:hello}") String greeting) {
        this.greeting = greeting;
    }

    @GetMapping("/api/hello")
    public Map<String, String> hello() {
        return Map.of(
                "greeting", greeting,
                "hostname", System.getenv().getOrDefault("HOSTNAME", "unknown"),
                "maxHeapMb", String.valueOf(Runtime.getRuntime().maxMemory() / 1024 / 1024));
    }
}
