{{if eq .Lang "ja"}}本人から依頼されたら、個人のチェックリスト項目を完了にします。関連するAIタスクはそのままです。{{else if eq .Lang "en"}}Mark a personal checklist item done when the person asks. Any linked AI task keeps its own status.{{else}}按用户要求完成一条个人待办。关联的 AI 任务仍有自己的完成状态。{{end}}{{template "shared/mcp_language" .}}

```json
{
  "type": "object",
  "additionalProperties": false,
  "required": ["id"],
  "properties": {
    "id": {"type": "string", "description": "The personal to-do ID."}
  }
}
```
