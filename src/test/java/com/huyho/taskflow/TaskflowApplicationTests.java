package com.huyho.taskflow;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@org.springframework.test.context.ActiveProfiles("test")
@SpringBootTest
@org.springframework.context.annotation.Import(com.huyho.taskflow.support.TestcontainersConfiguration.class)
class TaskflowApplicationTests {

	@Test
	void contextLoads() {
	}

}
