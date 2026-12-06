package e.s;

import java.util.List;
import org.quartz.Job;
import org.quartz.JobExecutionContext;
import org.springframework.batch.core.StepContribution;
import org.springframework.batch.core.scope.context.ChunkContext;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.item.ItemProcessor;
import org.springframework.batch.item.ItemReader;
import org.springframework.batch.item.ItemWriter;
import org.springframework.batch.repeat.RepeatStatus;

public class Jobs {
    static class Quartz implements Job {
        private Core core;

        public void execute(JobExecutionContext context) {
            core.touch(9);
        }
    }

    static class Step implements Tasklet {
        private Core core;

        public RepeatStatus execute(StepContribution contribution, ChunkContext chunkContext) {
            core.touch(10);
            return RepeatStatus.FINISHED;
        }
    }

    static class Reader implements ItemReader<Long> {
        private Core core;

        public Long read() {
            core.touch(11);
            return null;
        }
    }

    static class Processor implements ItemProcessor<Long, Long> {
        private Core core;

        public Long process(Long id) {
            core.touch(id);
            return id;
        }
    }

    static class Writer implements ItemWriter<Long> {
        private Core core;

        public void write(List<? extends Long> items) {
            core.touch(12);
        }
    }
}
