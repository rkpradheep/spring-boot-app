package com.server.framework.workflow;

import com.server.framework.common.DateUtil;
import com.server.framework.job.TaskEnum;
import com.server.framework.service.JobService;
import com.server.framework.service.WorkflowService;
import com.server.framework.workflow.definition.WorkFlowCommonEventType;
import com.server.framework.workflow.definition.WorkflowDefinition;
import com.server.framework.workflow.definition.WorkflowStep;
import com.server.framework.workflow.definition.WorkflowTransition;
import com.server.framework.workflow.executor.WorkflowExecutor;
import com.server.framework.workflow.model.WorkflowEvent;
import com.server.framework.workflow.model.WorkflowInstance;
import com.server.framework.workflow.model.WorkflowStatus;

import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.logging.Logger;

@Service public class WorkflowEngine
{

	private static final Logger LOGGER = Logger.getLogger(WorkflowEngine.class.getName());

	@Autowired private WorkflowService workflowService;

	@Autowired private WorkflowExecutor workflowExecutor;

	@Autowired private List<WorkflowDefinition> workflowDefinitions;

	@Autowired private JobService jobService;

	public void scheduleWorkflow(String workflowName, String ReferenceId, Object context, String createdBy) throws Exception
	{
		LOGGER.info("Starting workflow: " + workflowName + " with instance ID: " + ReferenceId);

		WorkflowDefinition definition = findWorkflowDefinition(workflowName);
		if(definition == null)
		{
			throw new IllegalArgumentException("Workflow definition not found: " + workflowName);
		}

		WorkflowInstance instance = new WorkflowInstance();
		instance.setReferenceID(ReferenceId);
		instance.setWorkflowName(workflowName);
		instance.setCurrentState(definition.getInitialState());
		instance.setContext(context);
		instance.setStatus(WorkflowStatus.RUNNING);
		instance.setStartTime(System.currentTimeMillis());
		instance.setLastUpdateTime(System.currentTimeMillis());
		instance.setCreatedBy(createdBy);
		instance.setLastModifiedBy(createdBy);

		workflowService.saveInstance(instance);

		scheduleWorkflowJobAfterCommit(instance.getReferenceID(), DateUtil.ONE_SECOND_IN_MILLISECOND);
	}

	public void processEvent(String instanceId, WorkflowEvent event)
	{
		LOGGER.info("Processing event: " + event.getEventType() + " for instance: " + instanceId);

		Optional<WorkflowInstance> instanceOpt = workflowService.getInstance(instanceId);
		if(instanceOpt.isEmpty())
		{
			LOGGER.warning("Workflow instance not found: " + instanceId);
			return;
		}

		WorkflowInstance instance = instanceOpt.get();

		if(WorkFlowCommonEventType.WORKFLOW_FAILED.getValue().equals(event.getEventType()))
		{
			markFailed(instance, event);
			return;
		}

		WorkflowDefinition definition = findWorkflowDefinition(instance.getWorkflowName());

		List<WorkflowTransition> validTransitions = definition.getValidTransitions(instance.getCurrentState(), event.getEventType());

		if(validTransitions.isEmpty())
		{
			instance.setStatus(WorkflowStatus.FAILED);
			workflowService.saveInstance(instance);
			LOGGER.warning("No valid transitions found for state: " + instance.getCurrentState() + " and event: " + event.getEventType());
			return;
		}

		WorkflowTransition transition = validTransitions.get(0);
		executeTransition(instance, transition, event);
	}

	public boolean retryWorkflow(String instanceId)
	{
		LOGGER.info("Retrying workflow instance: " + instanceId);

		Optional<WorkflowInstance> instanceOpt = workflowService.getInstance(instanceId);
		if(instanceOpt.isEmpty())
		{
			LOGGER.warning("Workflow instance not found for retry: " + instanceId);
			return false;
		}

		WorkflowInstance instance = instanceOpt.get();

		if(instance.getStatus() != WorkflowStatus.FAILED)
		{
			LOGGER.warning("Cannot retry workflow instance that is not in FAILED state: " + instanceId);
			return false;
		}

		// Give the step a chance to rewind / clean context before we reschedule.
		WorkflowDefinition definition = findWorkflowDefinition(instance.getWorkflowName());
		if(definition != null)
		{
			WorkflowStep step = definition.getStep(instance.getCurrentState());
			if(step != null)
			{
				try
				{
					step.onRetry(instance);
				}
				catch(Exception e)
				{
					LOGGER.warning("onRetry hook threw for " + instanceId + " at " + instance.getCurrentState() + ": " + e.getMessage());
				}
			}
		}

		instance.setStatus(WorkflowStatus.RUNNING);
		instance.setLastUpdateTime(System.currentTimeMillis());
		instance.setErrorMessage(null);

		workflowService.saveInstance(instance);
		workflowService.saveEvent(new WorkflowEvent("WORKFLOW_RETRY_REQUESTED"), instanceId);

		try
		{
			scheduleWorkflowJobAfterCommit(instanceId, DateUtil.ONE_SECOND_IN_MILLISECOND);
			LOGGER.info("Retry scheduled for " + instanceId + " at state " + instance.getCurrentState());
			return true;
		}
		catch(Exception e)
		{
			LOGGER.warning("Failed to reschedule retry for " + instanceId + ": " + e.getMessage());
			return false;
		}
	}

	public void executeCurrentStep(WorkflowInstance instance)
	{
		try
		{
			WorkflowStatus freshStatus = workflowService.getInstance(instance.getReferenceID())
				.map(WorkflowInstance::getStatus)
				.orElse(instance.getStatus());
			if(freshStatus != WorkflowStatus.RUNNING)
			{
				LOGGER.info("Skipping the process. Workflow instance " + instance.getReferenceID() + " is in status: " + freshStatus);
				return;
			}
			instance.setStatus(freshStatus);

			WorkflowDefinition definition = findWorkflowDefinition(instance.getWorkflowName());
			WorkflowStep currentStep = definition.getStep(instance.getCurrentState());

			if(currentStep == null)
			{
				LOGGER.warning("No step definition found for state: " + instance.getCurrentState());
				instance.setStatus(WorkflowStatus.FAILED);
				instance.setErrorMessage("No step definition found for state: " + instance.getCurrentState());
				workflowService.saveInstance(instance);
				return;
			}

			LOGGER.info("Executing step: " + currentStep.getName() + " for instance: " + instance.getReferenceID());

			WorkflowEvent result = workflowExecutor.executeStep(currentStep, instance);
			if(result != null)
			{
				((Map)instance.getContext()).put("error", result.getPayload().get("error"));
				WorkflowInstance saved = workflowService.saveInstance(instance);
				if(saved.getStatus() != WorkflowStatus.RUNNING)
				{
					LOGGER.info("Workflow " + instance.getReferenceID() + " is " + saved.getStatus() + " after step execution; dropping event " + result.getEventType());
					return;
				}
				processEvent(instance.getReferenceID(), result);
			}
			else
			{
				workflowService.saveInstance(instance);
			}

		}
		catch(Exception e)
		{
			LOGGER.severe("Error executing step for instance " + instance.getReferenceID() + ": " + e.getMessage());
			LOGGER.log(java.util.logging.Level.SEVERE, "Exception in executeStep", e);

			instance.setStatus(WorkflowStatus.FAILED);
			instance.setErrorMessage("Step execution failed: " + e.getMessage());
			instance.setLastUpdateTime(System.currentTimeMillis());
			workflowService.saveInstance(instance);
		}
	}

	private void executeTransition(WorkflowInstance instance, WorkflowTransition transition, WorkflowEvent event)
	{
		LOGGER.info("Executing transition: " + transition.getFromState() + " -> " + transition.getToState() + " for instance: " + instance.getReferenceID());

		try
		{
			instance.setCurrentState(transition.getToState());
			instance.setLastUpdateTime(System.currentTimeMillis());

			workflowService.saveEvent(event, instance.getReferenceID());

			if(transition.isTerminal())
			{

				WorkflowStatus existingStatus = workflowService.getInstance(instance.getReferenceID()).get().getStatus();
				if(existingStatus == WorkflowStatus.CANCELLED || existingStatus == WorkflowStatus.PAUSED)
				{
					LOGGER.log(Level.INFO, "Workflow instance {0} is already in terminal state: {1}. Skipping status update.", new Object[]{instance.getReferenceID(), existingStatus});
					return;
				}

				WorkflowStatus workflowStatus = event.getEventType().equals(WorkFlowCommonEventType.WORKFLOW_FAILED.getValue()) ? WorkflowStatus.FAILED : WorkflowStatus.COMPLETED;
				if(workflowStatus == WorkflowStatus.COMPLETED)
				{
					instance.setEventHistory(null);
				}
				instance.setStatus(workflowStatus);
				instance.setEndTime(System.currentTimeMillis());
			}

			workflowService.saveInstance(instance);

			if(!transition.isTerminal())
			{
				executeCurrentStep(instance);
			}

		}
		catch(Exception e)
		{
			LOGGER.severe("Error executing transition for instance " + instance.getReferenceID() + ": " + e.getMessage());
			LOGGER.log(java.util.logging.Level.SEVERE, "Exception in executeTransition", e);

			instance.setStatus(WorkflowStatus.FAILED);
			instance.setErrorMessage("Transition execution failed: " + e.getMessage());
			instance.setLastUpdateTime(System.currentTimeMillis());
			workflowService.saveInstance(instance);
		}
	}

	/**
	 * Schedules a WORKFLOW_TASK job so it fires AFTER the current DB transaction commits.
	 * If no transaction is active, fires immediately. Prevents the race where a job dispatcher
	 * tries to read the workflow instance before the enclosing @Transactional method commits.
	 */
	private void scheduleWorkflowJobAfterCommit(String instanceId, long delayMs)
	{
		Runnable schedule = () -> {
			try
			{
				String data = new JSONObject().put("instanceId", instanceId).toString();
				jobService.scheduleJob(TaskEnum.WORKFLOW_TASK.getTaskName(), data, delayMs);
			}
			catch(Exception e)
			{
				LOGGER.log(Level.SEVERE, "Failed to schedule workflow job for " + instanceId, e);
			}
		};

		if(TransactionSynchronizationManager.isSynchronizationActive())
		{
			TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization()
			{
				// Dispatch to a fresh thread: the committing thread still has the just-closed
				// EntityManager bound, which causes Spring Data's save() to silently no-op.
				@Override public void afterCommit()
				{
					CompletableFuture.runAsync(schedule);
				}
			});
		}
		else
		{
			schedule.run();
		}
	}

	private WorkflowDefinition findWorkflowDefinition(String workflowName)
	{
		return workflowDefinitions.stream().filter(def -> def.getName().equals(workflowName)).findFirst().orElse(null);
	}

	/**
	 * Looks up the YAML transition target for `(instance.currentState, eventName)`.
	 * Gates use this at pause-time to pre-stage the state the engine should run on resume —
	 * eliminating the two-pass pattern (post button → pause → self-loop on wake → resolve route).
	 * Returns null if no matching transition exists.
	 */
	public String resolveNextState(WorkflowInstance instance, String eventName)
	{
		WorkflowDefinition definition = findWorkflowDefinition(instance.getWorkflowName());
		if(definition == null) return null;
		List<WorkflowTransition> transitions = definition.getValidTransitions(instance.getCurrentState(), eventName);
		return transitions.isEmpty() ? null : transitions.get(0).getToState();
	}

	/**
	 * Quick DB check for polling steps to re-verify status mid-execution.
	 * Returns false if the instance is paused, cancelled, completed, or failed.
	 */
	public boolean isStillRunnable(String instanceId)
	{
		return workflowService.getInstance(instanceId)
			.map(WorkflowInstance::getStatus)
			.map(s -> s == WorkflowStatus.RUNNING)
			.orElse(false);
	}

	public boolean pauseWorkflow(String instanceId)
	{
		Optional<WorkflowInstance> opt = workflowService.getInstance(instanceId);
		if(opt.isEmpty()) return false;
		WorkflowInstance instance = opt.get();
		if(instance.getStatus() != WorkflowStatus.RUNNING)
		{
			LOGGER.warning("Cannot pause workflow in status " + instance.getStatus() + ": " + instanceId);
			return false;
		}
		instance.setStatus(WorkflowStatus.PAUSED);
		instance.setLastUpdateTime(System.currentTimeMillis());
		workflowService.saveInstance(instance);
		workflowService.saveEvent(new WorkflowEvent("WORKFLOW_PAUSED"), instanceId);
		LOGGER.info("Workflow paused: " + instanceId);
		return true;
	}

	/**
	 * Resume a paused workflow. The step that paused was expected to pre-stage the next state via
	 * `instance.setCurrentState(target)` before pausing — so on resume the engine executes that
	 * pre-staged state directly, not the gate step again. Optional `ctxOverlay` is merged into
	 * context before executing (used to carry button-click data like migration action).
	 */
	public boolean resumeWorkflow(String instanceId, Map<String, Object> ctxOverlay)
	{
		Optional<WorkflowInstance> opt = workflowService.getInstance(instanceId);
		if(opt.isEmpty()) return false;
		WorkflowInstance instance = opt.get();
		if(instance.getStatus() != WorkflowStatus.PAUSED)
		{
			LOGGER.warning("Cannot resume non-paused workflow (status=" + instance.getStatus() + "): " + instanceId);
			return false;
		}

		if(ctxOverlay != null && !ctxOverlay.isEmpty() && instance.getContext() instanceof Map)
		{
			@SuppressWarnings("unchecked")
			Map<String, Object> ctx = (Map<String, Object>) instance.getContext();
			ctx.putAll(ctxOverlay);
		}

		instance.setStatus(WorkflowStatus.RUNNING);
		instance.setLastUpdateTime(System.currentTimeMillis());
		workflowService.saveInstance(instance);
		workflowService.saveEvent(new WorkflowEvent("WORKFLOW_RESUMED"), instanceId);

		try
		{
			scheduleWorkflowJobAfterCommit(instanceId, DateUtil.ONE_SECOND_IN_MILLISECOND);
			LOGGER.info("Workflow resumed and rescheduled: " + instanceId + " at state " + instance.getCurrentState());
			return true;
		}
		catch(Exception e)
		{
			LOGGER.log(Level.SEVERE, "Failed to reschedule paused workflow " + instanceId, e);
			return false;
		}
	}

	public boolean resumeWorkflow(String instanceId)
	{
		return resumeWorkflow(instanceId, null);
	}

	/**
	 * Step reported failure. Keep currentState so retry re-runs the same step; set status=FAILED.
	 */
	private void markFailed(WorkflowInstance instance, WorkflowEvent event)
	{
		workflowService.saveEvent(event, instance.getReferenceID());

		Object err = event.getPayload() != null ? event.getPayload().get("error") : null;
		instance.setStatus(WorkflowStatus.FAILED);
		instance.setErrorMessage(err != null ? err.toString() : "Workflow failed");
		instance.setLastUpdateTime(System.currentTimeMillis());
		workflowService.saveInstance(instance);
		LOGGER.warning("Workflow " + instance.getReferenceID() + " failed at state " + instance.getCurrentState() + ": " + instance.getErrorMessage());
	}

	/**
	 * Request the engine to run the current state again after `delayMs`. Steps that need to poll
	 * an external system call this, then return null — same pattern as BuildInProgressStep.
	 */
	public void scheduleNextTick(String instanceId, long delayMs)
	{
		scheduleWorkflowJobAfterCommit(instanceId, delayMs);
	}

	public Optional<WorkflowInstance> getInstance(String instanceId)
	{
		return workflowService.getInstance(instanceId);
	}

	public List<WorkflowInstance> getAllInstances()
	{
		return workflowService.getAllInstances();
	}

	public List<WorkflowInstance> getInstancesByStatus(WorkflowStatus status)
	{
		return workflowService.getInstancesByStatus(status);
	}

	public void deleteWorkflow(String instanceId)
	{
		LOGGER.info("Deleting workflow instance: " + instanceId);

		try
		{
			workflowService.deleteInstance(instanceId);

			LOGGER.info("Workflow instance deleted successfully: " + instanceId);

		}
		catch(Exception e)
		{
			LOGGER.severe("Error deleting workflow instance " + instanceId + ": " + e.getMessage());
			throw new RuntimeException("Failed to delete workflow instance", e);
		}
	}
}
