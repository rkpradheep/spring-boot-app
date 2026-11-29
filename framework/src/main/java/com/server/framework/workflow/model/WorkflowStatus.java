package com.server.framework.workflow.model;

public enum WorkflowStatus
{
    RUNNING,    // Workflow is currently executing
    COMPLETED,  // Workflow completed successfully
    FAILED,     // Workflow failed and can be retried
    PAUSED,     // Workflow is paused (user-initiated OR waiting for external signal like a migration callback)
    CANCELLED   // Workflow was cancelled (terminal, user-initiated)
}
