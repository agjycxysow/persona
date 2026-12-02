{{if eq .Lang "ja"}}個人のチェックリスト項目の指定した項目だけを変更します。期限やリマインダーを消すには空文字列を指定します。{{else if eq .Lang "en"}}Change the supplied fields of a personal checklist item. Use an empty string to clear a due date or reminder.{{else}}只修改用户指定的个人待办字段。用空字符串清除截止日期或提醒。{{end}}{{template "shared/mcp_language" .}}

```json
{
  "type": "object",
  "additionalProperties": false,
  "required": ["id"],
  "properties": {
    "id": {"type": "string", "description": "The personal to-do ID."},
    "title": {"type": "string"},
    "notes": {"type": "string"},
    "due_date": {"type": "string", "description": "An all-day date in YYYY-MM-DD."},
    "due_at": {"type": "string", "description": "A due time in RFC3339."},
    "remind_at": {"type": "string", "description": "A reminder time in RFC3339."},
    "priority": {"type": "string", "enum": ["low", "normal", "high"]},
    "done": {"type": "boolean", "description": "True to complete, false to reopen."}
  }
}
```
