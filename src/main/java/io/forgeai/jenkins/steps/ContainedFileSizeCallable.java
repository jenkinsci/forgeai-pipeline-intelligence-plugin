package io.forgeai.jenkins.steps;

import hudson.remoting.VirtualChannel;
import jenkins.agents.ControllerToAgentFileCallable;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Runs on the agent node: the size of a file in bytes, or {@link #OUTSIDE} when the file is not really
 * inside the workspace.
 *
 * <p>A workspace can hold symbolic links that point elsewhere on the agent. On a pull request build the
 * repository content comes from whoever opened the pull request, so a link such as
 * {@code src/Config.java -> /home/jenkins/.ssh/id_rsa} must not be read, sent to the LLM and quoted back
 * in a report. Both paths are resolved through any links before they are compared.
 */
final class ContainedFileSizeCallable implements ControllerToAgentFileCallable<Long> {

    private static final long serialVersionUID = 1L;

    /** Returned for a file that resolves to somewhere outside the workspace, or that cannot be resolved. */
    static final long OUTSIDE = -1L;

    private final String workspace;

    ContainedFileSizeCallable(String workspace) {
        this.workspace = workspace;
    }

    @Override
    public Long invoke(File file, VirtualChannel channel) {
        try {
            Path root = Path.of(workspace).toRealPath();
            Path real = file.toPath().toRealPath();
            return real.startsWith(root) ? Files.size(real) : OUTSIDE;
        } catch (IOException | RuntimeException e) {
            return OUTSIDE; // a dangling link, or a path this file system cannot resolve
        }
    }
}
