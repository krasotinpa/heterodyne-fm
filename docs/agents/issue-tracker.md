# Issue tracker: GitHub

Issues and specs for this repo live as GitHub issues in `krasotinpa/heterodyne-fm`. Use the `gh` CLI for all operations.

## Conventions

- **Create an issue**: `gh issue create --title "..." --body "..."`. Use a heredoc for multi-line bodies.
- **Read an issue**: `gh issue view <number> --comments`, filtering comments by `jq` and also fetching labels.
- **List issues**: `gh issue list --state open --json number,title,body,labels,comments --jq '[.[] | {number, title, body, labels: [.labels[].name], comments: [.comments[].body]}]'` with appropriate `--label` and `--state` filters.
- **Comment on an issue**: `gh issue comment <number> --body "..."`
- **Apply / remove labels**: `gh issue edit <number> --add-label "..."` / `--remove-label "..."`
- **Close**: `gh issue close <number> --comment "..."`

Infer the repo from `git remote -v` — `gh` does this automatically when run inside a clone.

## Pull requests as a triage surface

**PRs as a request surface: no.** _(Set to `yes` if this repo treats external PRs as feature requests; `/triage` reads this flag.)_

When set to `yes`, PRs run through the same labels and states as issues, using the `gh pr` equivalents:

- **Read a PR**: `gh pr view <number> --comments` and `gh pr diff <number>` for the diff.
- **List external PRs for triage**: `gh pr list --state open --json number,title,body,labels,author,authorAssociation,comments` then keep only `authorAssociation` of `CONTRIBUTOR`, `FIRST_TIME_CONTRIBUTOR`, or `NONE` (drop `OWNER`/`MEMBER`/`COLLABORATOR`).
- **Comment / label / close**: `gh pr comment`, `gh pr edit --add-label`/`--remove-label`, `gh pr close`.

GitHub shares one number space across issues and PRs, so a bare `#42` may be either — resolve with `gh pr view 42` and fall back to `gh issue view 42`.

## When a skill says "publish to the issue tracker"

Create a GitHub issue.

## When a skill says "fetch the relevant ticket"

Run `gh issue view <number> --comments`.

## Wayfinding operations

Used by `/wayfinder`. The **map** is a single issue with **child** issues as tickets.

- **Map**: a single issue labelled `wayfinder:map`, holding the Notes / Decisions-so-far / Fog body. `gh issue create --label wayfinder:map`.
- **Child ticket**: an issue linked to the map as a GitHub sub-issue (`gh api` on the sub-issues endpoint). Where sub-issues aren't enabled, add the child to a task list in the map body and put `Part of #<map>` at the top of the child body. Labels: `wayfinder:<type>` (`research`/`prototype`/`grilling`/`task`). For maps and child tickets, add the executor label from [the project triage rules](triage-labels.md) when preparing the queue. Once claimed, the ticket is assigned to the driving dev.
- **Blocking**: GitHub's **native issue dependencies** — the canonical, UI-visible representation. Add an edge with `gh api --method POST repos/<owner>/<repo>/issues/<child>/dependencies/blocked_by -F issue_id=<blocker-db-id>`, where `<blocker-db-id>` is the blocker's numeric **database id** (`gh api repos/<owner>/<repo>/issues/<n> --jq .id`, _not_ the `#number` or `node_id`). GitHub reports `issue_dependencies_summary.blocked_by` (open blockers only — the live gate). Where dependencies aren't available, fall back to a `Blocked by: #<n>, #<n>` line at the top of the child body. A ticket is unblocked when every blocker is closed.
- **Frontier query**: list the map's open children (`gh issue list --state open`, scoped to the map's sub-issues / task list), keep tickets labelled for the executor taking this turn, then drop any with an open blocker (`issue_dependencies_summary.blocked_by > 0`, or an open issue in the `Blocked by` line) or an assignee; first in map order wins.
- **Claim**: `gh issue edit <n> --add-assignee @me` — the session's first write on an unclaimed ticket for that executor. Preserve another executor's active claim.
- **Handoff**: record the completed stage and next action, change the executor label, and transfer or release the outgoing assignment when it would prevent the next executor from claiming the ticket. Keep the issue open.
- **Resolve**: after all mandatory criteria are met, `gh issue comment <n> --body "<answer>"`, then `gh issue close <n>`, then append a context pointer (gist + link) to the map's Decisions-so-far.

## Текущий этап карты

В теле родительской Issue держи один короткий раздел «Текущий этап» с пятью полями.

- **Этап** — текущая работа или приёмка.
- **Принятый результат** — последнее принятое решение или завершённый этап со ссылкой на решение владельца, PR или отчёт проверки.
- **Следующее действие** — конкретный шаг и его исполнитель, Codex или владелец, со ссылкой на задачу.
- **Блокеры** — ссылки на открытые зависимости или ожидаемое решение. При их отсутствии укажи «Нет».
- **Условие перехода** — наблюдаемый результат, после которого можно начать следующий этап.

Исполнитель завершённого этапа обновляет раздел при фиксации результата и при передаче работы. Исполнитель текущего этапа обновляет его при изменении следующего действия или блокера. Решение владельца может записать Codex со ссылкой на подтверждение владельца. При возобновлении прочитай раздел и затем сверь в GitHub состояния, метки, назначения и открытые зависимости дочерних задач. При расхождении обнови запись по этим данным. Сохраняй действующие назначения и пользуйся уже записанными решениями.

Для карты интерфейса используй такой маршрут.

| Этап | Условие перехода |
|---|---|
| Аудит | Наблюдения зафиксированы и связаны с пунктами карты. |
| Решения | Согласованные изменения, открытые вопросы и критерии записаны. |
| Прототип | Владелец выбрал вариант и получил интерактивный прототип выбранного варианта для приёмки. |
| Приёмка дизайна | Владелец принял конкретную версию прототипа и разрешил реализацию. Сохрани решение о выборе варианта отдельно от разрешения на реализацию, даже если владелец сообщил оба решения вместе. |
| Реализация | Изменения готовы к проверке по критериям дочерних задач. |
| Программные проверки | Отчёты, действующие проверки и ревью подтверждают результат. Перед приёмкой на ГУ сверь закрытие открытых зависимостей задачи приёмки. |
| Приёмка на штатном ГУ | Владелец записал результаты проверки на конкретной сборке и подтвердил выполнение критериев карты. |

Для других типов карт укажи в карте, какие этапы неприменимы и по какой причине. Применяй действующие требования к проверкам и приёмке по области работ.
