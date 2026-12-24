package com.kubilay.ticketrush;

import org.springframework.boot.SpringApplication;

public class TestTicketRushEngineApplication {

	public static void main(String[] args) {
		SpringApplication.from(TicketRushEngineApplication::main).with(TestcontainersConfiguration.class).run(args);
	}

}
