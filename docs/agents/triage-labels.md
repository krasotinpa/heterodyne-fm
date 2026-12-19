# Triage Labels

The skills speak in terms of five canonical triage roles. This file maps those roles to the actual label strings used in this repo's issue tracker.

| Label in mattpocock/skills | Label in our tracker | Meaning                                  |
| -------------------------- | -------------------- | ---------------------------------------- |
| `needs-triage`             | `needs-triage`       | Maintainer needs to evaluate this issue  |
| `needs-info`               | `needs-info`         | Waiting on reporter for more information |
| `ready-for-agent`          | `ready-for-agent`    | Fully specified, ready for an AFK agent  |
| `ready-for-human`          | `ready-for-human`    | Next step requires the owner            |
| `wontfix`                  | `wontfix`            | Will not be actioned                     |

When a skill mentions a role (e.g. "apply the AFK-ready triage label"), use the corresponding label string from this table.

## Подготовка очереди

Перед выполнением очереди проверь все открытые issues, включая карты и билеты Wayfinder. Сохрани предметные метки, метки типа и действующие назначения. Укажи в описании первое действие, входные данные, зависимости и проверяемый результат. Для кода укажи область файлов.

1. Поставь `ready-for-agent`, когда следующий этап Codex может выполнить автономно по указанным входам. Отметь `ready-for-human`, когда требуется решение владельца, оборудование или живая приёмка.
2. Оставь одну метку исполнителя. Для задачи, которая ждёт сведений, назови конкретное действие владельца и ожидаемый ответ. Для карты укажи, кто принимает итог и по каким результатам дочерних задач.
3. Проверь открытые блокеры в GitHub и в тексте. Метка указывает исполнителя следующего этапа. Начинать его можно после выполнения зависимостей. Работай над одной задачей за раз.
4. При передаче в той же issue запиши результат этапа, укажи следующее действие и смени метку исполнителя. Если этап карты или следующее действие изменились, обнови [текущий этап карты](issue-tracker.md#текущий-этап-карты). Закрой issue после проверки всех обязательных критериев.

```text
Следующее действие → исполнитель → проверка зависимостей → работа → приёмка или передача
```
