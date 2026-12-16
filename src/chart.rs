use crate::ai::validate_generated;
use crate::scale::Scale;
use crate::{
    Block, ChartCell, ChartDetail, ChartLeaf, ChartRecipe, ChartView, FlowStep, GeneratedRecipe,
    GeneratedStep, Ingredient, Recipe, ViewStep,
};
use std::collections::HashSet;

pub(crate) fn selected_chart_step(requested: Option<usize>, step_count: usize) -> Option<usize> {
    if step_count == 0 {
        None
    } else {
        requested.map(|step| step.saturating_sub(1).min(step_count - 1))
    }
}

fn ingredient_line(ingredient: &Block) -> String {
    format!(
        "{} {} {}",
        ingredient.quantity, ingredient.unit, ingredient.text
    )
    .trim()
    .to_string()
}

/// Ingredients a step names by explicit quantity, unit and keyword, used when
/// a step has no saved ingredient links.
pub(crate) fn infer_step_ingredients(step: &str, ingredients: &[Block]) -> Vec<String> {
    let lower = step.to_lowercase();
    let words: HashSet<String> = lower
        .split(|character: char| !character.is_alphanumeric())
        .filter(|word| !word.is_empty())
        .map(str::to_string)
        .collect();
    ingredients
        .iter()
        .filter(|ingredient| {
            if ingredient.quantity.is_empty() || ingredient.unit.is_empty() {
                return false;
            }
            let unit = ingredient.unit.to_lowercase();
            let keyword = ingredient
                .text
                .to_lowercase()
                .split(|character: char| !character.is_alphanumeric())
                .rfind(|word| word.len() > 2)
                .unwrap_or_default()
                .to_string();
            lower.contains(&ingredient.quantity.to_lowercase())
                && words.contains(&unit)
                && words.contains(&keyword)
        })
        .map(ingredient_line)
        .collect()
}

pub(crate) fn build_chart(
    recipe: &Recipe,
    ingredients: &[Block],
    steps: &[ViewStep],
    requested: Option<usize>,
    scale: &Scale,
) -> ChartView {
    let rich = (!recipe.chart_json.trim().is_empty())
        .then_some(recipe.chart_json.as_str())
        .and_then(|raw| serde_json::from_str::<ChartRecipe>(raw).ok())
        .filter(|chart| chart.version == 1 && chart.steps.len() == steps.len())
        .filter(|chart| {
            let candidate = GeneratedRecipe {
                title: recipe.title.clone(),
                plate_name: String::new(),
                description: String::new(),
                prep_minutes: 0,
                cook_minutes: 0,
                servings: 0,
                serving_choices: Vec::new(),
                ingredients: ingredients
                    .iter()
                    .map(|block| Ingredient {
                        name: block.text.clone(),
                        quantity: block.quantity.clone(),
                        unit: block.unit.clone(),
                        optional: block.optional(),
                    })
                    .collect(),
                steps: chart
                    .steps
                    .iter()
                    .enumerate()
                    .map(|(index, step)| GeneratedStep {
                        text: steps[index].block.text.clone(),
                        chart_label: step.chart_label.clone(),
                        timer_seconds: step.timer_seconds,
                        ingredient_uses: step.ingredient_uses.clone(),
                        input_steps: step.input_steps.clone(),
                        ingredients: Vec::new(),
                    })
                    .collect(),
            };
            validate_generated(&candidate).is_ok()
        });
    let using_rich = rich.is_some();
    let flow: Vec<FlowStep> = if let Some(chart) = rich {
        chart
            .steps
            .into_iter()
            .map(|step| FlowStep {
                label: step.chart_label,
                timer_seconds: step.timer_seconds,
                additions: step
                    .ingredient_uses
                    .into_iter()
                    .filter_map(|use_| {
                        ingredients.get(use_.ingredient).map(|ingredient| {
                            format!("{} {}", scale.line(&use_.amount), ingredient.text)
                                .trim()
                                .to_string()
                        })
                    })
                    .collect(),
                inputs: step.input_steps,
            })
            .collect()
    } else {
        steps
            .iter()
            .enumerate()
            .map(|(index, step)| FlowStep {
                label: step
                    .block
                    .text
                    .split_whitespace()
                    .take(5)
                    .collect::<Vec<_>>()
                    .join(" "),
                timer_seconds: 0,
                additions: step.ingredients.clone(),
                inputs: if index == 0 {
                    Vec::new()
                } else {
                    vec![index - 1]
                },
            })
            .collect()
    };
    let unlinked = if using_rich {
        Vec::new()
    } else {
        let used: Vec<String> = steps
            .iter()
            .flat_map(|step| step.ingredients.iter())
            .map(|line| line.to_lowercase())
            .collect();
        ingredients
            .iter()
            .filter(|ingredient| {
                let name = ingredient.text.to_lowercase();
                !used.iter().any(|line| line.contains(&name))
            })
            .map(|ingredient| scale.line(&ingredient_line(ingredient)))
            .collect()
    };
    let selected = selected_chart_step(requested, flow.len());
    let mut leaves = Vec::<(String, usize)>::new();
    let mut ranges = vec![(0usize, 0usize); flow.len()];
    fn layout(
        index: usize,
        flow: &[FlowStep],
        leaves: &mut Vec<(String, usize)>,
        ranges: &mut [(usize, usize)],
    ) {
        let start = leaves.len();
        for &input in &flow[index].inputs {
            layout(input, flow, leaves, ranges);
        }
        for item in &flow[index].additions {
            leaves.push((item.clone(), index));
        }
        if flow[index].inputs.is_empty() && flow[index].additions.is_empty() {
            leaves.push(("Preparation".into(), index));
        }
        ranges[index] = (start, leaves.len().max(start + 1));
    }
    if !flow.is_empty() {
        layout(flow.len() - 1, &flow, &mut leaves, &mut ranges);
    }
    let mut active_steps = HashSet::new();
    fn ancestors(index: usize, flow: &[FlowStep], active: &mut HashSet<usize>) {
        if active.insert(index) {
            for &input in &flow[index].inputs {
                ancestors(input, flow, active);
            }
        }
    }
    if let Some(current) = selected {
        ancestors(current, &flow, &mut active_steps);
    }
    let is_selected = selected.is_some();
    let leaves = leaves
        .into_iter()
        .enumerate()
        .map(|(row, (label, source))| ChartLeaf {
            label,
            row,
            active: active_steps.contains(&source),
            dimmed: is_selected && !active_steps.contains(&source),
        })
        .collect();
    let cells = flow
        .iter()
        .enumerate()
        .map(|(step, item)| {
            let (row, end) = ranges[step];
            ChartCell {
                step: step + 1,
                label: item.label.clone(),
                row,
                span: (end - row).max(1),
                active: selected == Some(step),
                dimmed: is_selected && !active_steps.contains(&step),
                href: format!(
                    "/recipes/{}?view=chart&step={}{}",
                    recipe.id,
                    step + 1,
                    scale.query
                ),
            }
        })
        .collect();
    let detail = selected.map(|step| ChartDetail {
        step: step + 1,
        text: steps[step].block.text.clone(),
        additions: flow[step].additions.clone(),
        timer_seconds: flow[step].timer_seconds,
        previous_href: format!(
            "/recipes/{}?view=chart&step={}{}",
            recipe.id, step, scale.query
        ),
        next_href: format!(
            "/recipes/{}?view=chart&step={}{}",
            recipe.id,
            step + 2,
            scale.query
        ),
        has_previous: step > 0,
        has_next: step + 1 < flow.len(),
        moment: steps[step].moment.clone(),
    });
    ChartView {
        cells,
        leaves,
        unlinked,
        detail,
        step_count: flow.len(),
    }
}
