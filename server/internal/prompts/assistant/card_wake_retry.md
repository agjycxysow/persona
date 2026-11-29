{{if eq .Language "zh-Hans"}}上一个回合没有处理这张卡片。请在本回合处理。{{if .OwnerAnswer}}先核对用户选定的操作是否已执行，再继续处理并告诉用户结果。{{else}}请使用 interaction_answer 回答这张卡片，或在适用时用 ask_escalate 转交。{{end}}
{{else if eq .Language "ja"}}前のターンでこのカードが処理されませんでした。このターンで対応してください。{{if .OwnerAnswer}}ユーザーが選んだ操作が実行済みか確認してから対応し、結果をユーザーに伝えてください。{{else}}interaction_answer でカードに回答するか、必要に応じて ask_escalate で引き継いでください。{{end}}
{{else}}The previous turn left this card unhandled. Take action in this turn. {{if .OwnerAnswer}}Check whether the user's choice was already carried out before proceeding, and tell the user the result.{{else}}Use interaction_answer to answer this specific card, or ask_escalate if it needs escalation.{{end}}
{{end}}
{{.Original}}
