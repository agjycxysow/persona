{{if eq .Lang "ja"}}個人のチェックリストを新しい順に表示します。完了済みの項目も含みます。{{else if eq .Lang "en"}}List the personal checklist, newest first, including completed items.{{else}}按创建时间从新到旧列出个人清单，包含已完成的待办。{{end}}{{template "shared/mcp_language" .}}

```json
{
  "type": "object",
  "additionalProperties": false,
  "properties": {}
}
```
