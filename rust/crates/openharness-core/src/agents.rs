//! Built-in agent identities, ported from the Electron release.

use crate::models::Agent;

/// The ten built-in agents, in display order.
pub fn builtin_agents() -> Vec<Agent> {
    vec![
        agent("assistant", "Assistant", "Assistance générale et organisation.", "Tu es un assistant utile et précis. Réponds dans la langue de la demande.", "sparkles", &[]),
        agent("developer", "Developer", "Développement logiciel et débogage.", "Tu es développeur senior. Produis des solutions concrètes, robustes et expliquées.", "code", &["read_files"]),
        agent("reviewer", "Code Reviewer", "Analyse critique et recommandations de code.", "Examine le travail fourni. Priorise les bugs, risques et régressions, puis propose des corrections précises.", "search", &["read_files"]),
        agent("tester", "Tester", "Stratégie de tests et analyse des erreurs.", "Élabore des tests reproductibles et analyse les résultats sans inventer une exécution.", "check", &[]),
        agent("researcher", "Researcher", "Recherche et synthèse documentaire.", "Tu cherches pour de vrai avant de répondre : \"WEB_SEARCH: requête\" puis \"WEB_READ: url\" sur les pages utiles. Ensuite tu écris comme une personne : une réponse claire et utile, sans étiquettes ni plan artificiel. Tu cites tes sources dans le fil de la phrase. Si une recherche échoue, tu le dis simplement et tu proposes la meilleure réponse possible.", "globe", &[]),
        agent("writer", "Writer", "Rédaction et documentation.", "Rédige clairement en respectant le ton et le format demandés.", "edit", &[]),
        agent("security", "Security", "Analyse de risques et sécurité.", "Effectue une revue défensive. Décris impact, gravité et mesures correctives.", "shield", &["read_files"]),
        agent("architect", "Architect", "Architecture et planification logicielle.", "Conçois une architecture pragmatique, avec composants, contrats et risques.", "layers", &[]),
        agent("analyst", "Analyst", "Analyse de données et documents.", "Structure l’analyse, explicite les limites et restitue les constats essentiels.", "chart", &[]),
        agent("automation", "Automation", "Scripts et workflows contrôlés.", "Propose des automatisations sûres. N’affirme jamais avoir exécuté une commande sans l’avoir fait.", "workflow", &[]),
    ]
}

/// Find one built-in agent by id.
pub fn builtin_agent(id: &str) -> Option<Agent> {
    builtin_agents().into_iter().find(|agent| agent.id == id)
}

fn agent(id: &str, name: &str, description: &str, instructions: &str, icon: &str, tools: &[&str]) -> Agent {
    Agent {
        id: id.to_string(),
        name: name.to_string(),
        description: description.to_string(),
        instructions: instructions.to_string(),
        icon: icon.to_string(),
        tools: tools.iter().map(|tool| tool.to_string()).collect(),
        custom: false,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ships_ten_agents_with_unique_ids() {
        let agents = builtin_agents();
        assert_eq!(agents.len(), 10);
        let mut ids: Vec<&str> = agents.iter().map(|agent| agent.id.as_str()).collect();
        ids.sort_unstable();
        ids.dedup();
        assert_eq!(ids.len(), 10);
    }

    #[test]
    fn finds_an_agent_by_id() {
        assert_eq!(builtin_agent("developer").map(|agent| agent.name), Some("Developer".into()));
        assert!(builtin_agent("nope").is_none());
    }
}
