package dev.bridget.k8s_lab;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class SlowStart {

    public SlowStart(@Value("${DEMO_STARTUP_DELAY_MS:0}") long delayMs)
            throws InterruptedException {
        System.out.println("SlowStart delayMs=" + delayMs);
        if (delayMs > 0) {
            Thread.sleep(delayMs);
        }
    }
}
