package personaltodos

import (
	"context"
	"encoding/json"

	"github.com/nwverse/persona/server/internal/modapi"
	"github.com/nwverse/persona/server/internal/prompts"
)

type itemToolArgs struct {
	ID modapi.PersonalTodoID `json:"id"`
}

type updateToolArgs struct {
	itemToolArgs
	modapi.PersonalTodoEdit
}

func (s service) tools() []modapi.MCPTool {
	return []modapi.MCPTool{
		personalTool(s, "personal_todo_list", func(ctx context.Context, _ struct{}) (listResponse, error) {
			return s.listItems(ctx)
		}),
		personalTool(s, "personal_todo_create", func(ctx context.Context, in createItemRequest) (itemResponse, error) {
			item, err := s.port.Create(ctx, in.Title, in.Notes, in.PersonalTodoPlan)
			return itemResponse{Item: item}, err
		}),
		personalTool(s, "personal_todo_update", func(ctx context.Context, in updateToolArgs) (itemResponse, error) {
			item, err := s.port.Edit(ctx, in.ID, in.PersonalTodoEdit)
			return itemResponse{Item: item}, err
		}),
		personalTool(s, "personal_todo_complete", func(ctx context.Context, in itemToolArgs) (itemResponse, error) {
			item, err := s.port.Edit(ctx, in.ID, modapi.PersonalTodoEdit{Done: modapi.PersonalTodoComplete})
			return itemResponse{Item: item}, err
		}),
		personalTool(s, "personal_todo_delegate", func(ctx context.Context, in itemToolArgs) (modapi.PersonalTodoDelegation, error) {
			return s.port.Delegate(ctx, in.ID)
		}),
	}
}

func personalTool[A, R any](s service, name string, run func(context.Context, A) (R, error)) modapi.MCPTool {
	tool := prompts.Tool(name)
	return modapi.Tool(name, tool.Description, modapi.ToolSchema(tool.InputSchema), func(ctx context.Context, _ modapi.ToolCall, in A) (modapi.ToolResult, error) {
		if s.port == nil {
			return modapi.ToolResult{}, modapi.ErrPersonalTodoUnavailable
		}
		result, err := run(ctx, in)
		if err != nil {
			return modapi.ToolResult{}, err
		}
		raw, err := json.Marshal(result)
		return modapi.ToolText(string(raw)), err
	})
}
