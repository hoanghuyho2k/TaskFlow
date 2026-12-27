package com.huyho.taskflow.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import com.huyho.taskflow.project.Project;
import com.huyho.taskflow.project.ProjectRepository;
import com.huyho.taskflow.support.TestcontainersConfiguration;
import com.huyho.taskflow.user.User;

/**
 * Not @Transactional: these tests commit real transactions so the version
 * column behaves exactly as it does under concurrent production traffic.
 */
@WithMockUser(username = "1")
@ActiveProfiles("test")
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@AutoConfigureMockMvc
class TaskOptimisticLockingTests {

    @Autowired private MockMvc mvc;
    @Autowired private TaskRepository tasks;
    @Autowired private ProjectRepository projects;
    @Autowired private PlatformTransactionManager transactionManager;

    private Long projectId;

    private Long createTask() {
        Project project = projects.save(new Project("Locking project", null, User.reference(1L)));
        projectId = project.getId();
        return tasks.save(new Task(project, "Original", null)).getId();
    }

    @AfterEach
    void cleanUp() {
        if (projectId != null) {
            projects.deleteById(projectId);
        }
    }

    @Test
    void successfulUpdateIncrementsVersion() throws Exception {
        Long id = createTask();
        mvc.perform(get("/api/tasks/{id}", id)).andExpect(jsonPath("$.version").value(0));
        mvc.perform(put("/api/tasks/{id}", id).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"First edit\",\"priority\":\"HIGH\",\"version\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1));
    }

    @Test
    void staleUpdateIsRejectedWithConflictAndDoesNotOverwrite() throws Exception {
        Long id = createTask();
        // Two clients read version 0; the first one saves.
        mvc.perform(put("/api/tasks/{id}", id).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Saved by Alice\",\"priority\":\"HIGH\",\"version\":0}"))
                .andExpect(status().isOk());
        // The second client still holds version 0 and must not silently overwrite Alice's change.
        mvc.perform(put("/api/tasks/{id}", id).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Saved by Bob\",\"priority\":\"LOW\",\"version\":0}"))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.currentVersion").value(1));
        Task stored = tasks.findById(id).orElseThrow();
        assertThat(stored.getTitle()).isEqualTo("Saved by Alice");
        assertThat(stored.getPriority()).isEqualTo(TaskPriority.HIGH);
    }

    @Test
    void staleStatusChangeIsRejectedWithConflict() throws Exception {
        Long id = createTask();
        mvc.perform(patch("/api/tasks/{id}/status", id).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"IN_PROGRESS\",\"version\":0}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1));
        mvc.perform(patch("/api/tasks/{id}/status", id).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"DONE\",\"version\":0}"))
                .andExpect(status().isConflict());
        assertThat(tasks.findById(id).orElseThrow().getStatus()).isEqualTo(TaskStatus.IN_PROGRESS);
    }

    @Test
    void requestsWithoutVersionRemainBackwardCompatible() throws Exception {
        Long id = createTask();
        mvc.perform(patch("/api/tasks/{id}/status", id).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"DONE\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void negativeVersionIsRejected() throws Exception {
        Long id = createTask();
        mvc.perform(put("/api/tasks/{id}", id).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"x\",\"priority\":\"HIGH\",\"version\":-1}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void concurrentTransactionsCannotBothCommitFromTheSameVersion() {
        Long id = createTask();
        TransactionTemplate outer = new TransactionTemplate(transactionManager);
        TransactionTemplate inner = new TransactionTemplate(transactionManager);
        inner.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        assertThatThrownBy(() -> outer.executeWithoutResult(status -> {
            Task staleCopy = tasks.findById(id).orElseThrow();
            // Another transaction commits a change to the same row in the meantime.
            inner.executeWithoutResult(innerStatus ->
                    tasks.findById(id).orElseThrow().changeStatus(TaskStatus.DONE));
            staleCopy.updateDetails("Lost update", null, TaskPriority.LOW);
            tasks.flush();
        })).isInstanceOf(ObjectOptimisticLockingFailureException.class);

        Task stored = tasks.findById(id).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(TaskStatus.DONE);
        assertThat(stored.getTitle()).isEqualTo("Original");
        assertThat(stored.getVersion()).isEqualTo(1);
    }
}
