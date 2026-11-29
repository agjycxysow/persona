package devicewire

// PersonaSessionFilter is the hub's override of the machines' file defaults.
type PersonaSessionFilter string

const (
	PersonaSessionFilterDefault PersonaSessionFilter = ""
	PersonaSessionFilterOn      PersonaSessionFilter = "on"
	PersonaSessionFilterOff     PersonaSessionFilter = "off"
)

func PersonaSessionFilterOf(on bool) PersonaSessionFilter {
	if on {
		return PersonaSessionFilterOn
	}
	return PersonaSessionFilterOff
}
