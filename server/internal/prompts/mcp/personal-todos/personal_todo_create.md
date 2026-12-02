{{if eq .Lang "ja"}}依頼された項目を個人のチェックリストに追加します。期限は日付または日時で指定できます。{{else if eq .Lang "en"}}Save a requested item in the personal checklist. If the person gives a due date, use either a date or a timestamp.{{else}}把用户要求记录的事项加入个人清单。截止日期可指定为全天日期或具体时间。{{end}}{{template "shared/mcp_language" .}}

```json
{
  "type": "object",
  "additionalProperties": false,
  "required": ["title"],
  "properties": {
    "title": {"type": "string"},
    "notes": {"type": "string"},
    "due_date": {"type": "string", "description": "An all-day date in YYYY-MM-DD."},
    "due_at": {"type": "string", "description": "A due time in RFC3339."},
    "remind_at": {"type": "string", "description": "A reminder time in RFC3339."},
    "priority": {"type": "string", "enum": ["low", "normal", "high"]}
  }
}
```
