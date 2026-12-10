package usage

import (
	"encoding/json"
	"os"
	"regexp"
	"strings"

	"clauderc/internal/agent/config"
	"clauderc/internal/protocol"
)

var planRate = regexp.MustCompile(`_[0-9]+x$`)

func (h *Handler) account() *protocol.Account {
	raw, err := os.ReadFile(config.GlobalConfig(h.opts.ClaudeDir))
	if err != nil {
		return nil
	}
	var file struct {
		OAuthAccount *struct {
			ID    string `json:"accountUuid"`
			Email string `json:"emailAddress"`
			Type  string `json:"organizationType"`
			Tier  string `json:"organizationRateLimitTier"`
		} `json:"oauthAccount"`
	}
	if json.Unmarshal(raw, &file) != nil || file.OAuthAccount == nil {
		return nil
	}
	a := file.OAuthAccount
	plan := strings.TrimPrefix(a.Type, "claude_")
	if plan != "" {
		plan = strings.ToUpper(plan[:1]) + plan[1:]
		if rate := planRate.FindString(a.Tier); rate != "" {
			plan += " " + rate[1:]
		}
	}
	return &protocol.Account{ID: a.ID, Email: a.Email, Plan: plan}
}
