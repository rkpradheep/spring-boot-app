package com.server.framework.workflow.definition;

import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public class YamlWorkflowDefinition extends WorkflowDefinition
{
	@Autowired
	private StepRegistry stepRegistry;

	private final Map<String, Object> data;

	public YamlWorkflowDefinition(Map<String, Object> data)
	{
		this.data = Objects.requireNonNull(data, "yaml data required");
	}

	@Override
	protected void initializeDefinition()
	{
		setName(stringField("name"));
		setVersion(stringField("version"));
		setDescription(stringField("description"));
		setInitialState(stringField("initial_state"));
		setSteps(new HashMap<>());
		setTransitions(new HashMap<>());

		bindSteps();
		bindTransitions();
	}

	@SuppressWarnings("unchecked")
	private void bindSteps()
	{
		Map<String, Object> rawSteps = (Map<String, Object>) data.get("steps");
		if(rawSteps == null) return;

		for(Map.Entry<String, Object> entry : rawSteps.entrySet())
		{
			String stateName = entry.getKey();
			Map<String, Object> cfg = (Map<String, Object>) entry.getValue();
			String action = stringFrom(cfg, "action");
			WorkflowStep step = stepRegistry.resolve(action);

			String typeStr = stringFrom(cfg, "type");
			if(typeStr != null) step.setType(WorkflowStep.StepType.valueOf(typeStr));

			addStep(stateName, step);
		}
	}

	@SuppressWarnings("unchecked")
	private void bindTransitions()
	{
		List<Map<String, Object>> rawTransitions = (List<Map<String, Object>>) data.get("transitions");
		if(rawTransitions == null) return;

		Map<String, List<WorkflowTransition>> grouped = new HashMap<>();
		for(Map<String, Object> t : rawTransitions)
		{
			String from = stringFrom(t, "from");
			String to = stringFrom(t, "to");
			String event = stringFrom(t, "event");
			boolean terminal = Boolean.TRUE.equals(t.get("terminal"));

			WorkflowTransition transition = new WorkflowTransition(from, to, event, terminal);
			transition.setDescription(stringFrom(t, "description"));
			transition.setCondition(stringFrom(t, "condition"));

			grouped.computeIfAbsent(from, k -> new ArrayList<>()).add(transition);
		}
		setTransitions(grouped);
	}

	private String stringField(String key)
	{
		Object v = data.get(key);
		return v != null ? v.toString() : null;
	}

	private static String stringFrom(Map<String, Object> map, String key)
	{
		if(map == null) return null;
		Object v = map.get(key);
		return v != null ? v.toString() : null;
	}
}
