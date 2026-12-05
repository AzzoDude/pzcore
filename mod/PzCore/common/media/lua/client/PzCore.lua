-- PzCore mod marker + one-time setup prompt.
--
-- The engine work is done by the Java agent + Rust native backend. This file
-- only shows a dialog when the agent is not attached and hands the installer
-- to Windows; all file changes happen in Install-PzCore.ps1 after the game
-- exits.
--
-- After the one-time setup, PzCore-Guard watches the in-game mod toggle:
-- enabling the mod adds the launcher arguments, disabling it restores the
-- original ProjectZomboid64.json. Heap size is read from
-- Zomboid/PzCore/config.ini.

require "ISUI/ISPanel"
require "ISUI/ISButton"

PzCore = PzCore or {}
PzCore.version = "0.1.0"
PzCore.prompted = false
PzCore.reportedActive = false

local FONT = UIFont.Small

local function readAgentState()
    local reader = nil

    if getModStorage then
        local ok, result = pcall(function()
            return getModStorage():reader("agent-state.txt")
        end)
        if ok then
            reader = result
        end
    end

    if not reader then
        local ok, result = pcall(getFileReader, "agent-state.txt", true)
        if ok then
            reader = result
        end
    end

    if not reader then
        return nil
    end

    local state = {}
    local line = reader:readLine()
    while line do
        local key, value = line:match("^([^=]+)=(.*)$")
        if key then
            state[key] = value
        end
        line = reader:readLine()
    end
    reader:close()
    return state
end

local function agentStatus()
    local state = readAgentState()
    if not state then
        return false, "not installed"
    end

    local beat = tonumber(state.beat) or 0
    if os.time() - beat > 300 then
        return false, "stale marker"
    end
    if state.abi and state.abi ~= "2" then
        return false, "ABI mismatch"
    end
    if state.version ~= PzCore.version then
        print(
            "[PzCore] marker version "
            .. tostring(state.version)
            .. " != mod "
            .. PzCore.version
            .. " (agent is still active)"
        )
    end
    return true, "active"
end

-- getModInfo() takes the absolute mod directory (the same strings returned by
-- getModDirectoryTable), not the mod id. Match by id to find our own folder.
local function findSelfModDir()
    local dirs = getModDirectoryTable and getModDirectoryTable()
    if dirs then
        for _, dir in ipairs(dirs) do
            local info = getModInfo(dir)
            if info and info:getId() == "PzCore" then
                return info:getDir()
            end
        end
    end

    if getModInfoByID then
        local info = getModInfoByID("PzCore")
        if info then
            return info:getDir()
        end
    end

    return nil
end

local function setupCommandPath()
    local dir = findSelfModDir()
    if not dir then
        return nil, nil
    end
    dir = dir:gsub("[/\\]+$", "")
    return dir .. "/install/Run-PzCore-Setup.cmd", dir
end

local function measureWidth(lines, padding)
    local width = 420
    for _, line in ipairs(lines) do
        width = math.max(
            width,
            getTextManager():MeasureStringX(FONT, line) + padding * 2
        )
    end
    return width
end

-- Multiline, padded panel. ISModalDialog only draws a single centered line.
function PzCore:showDialog(lines, buttons)
    local padding = 18
    local lineGap = 4
    local buttonHeight = 25
    local buttonWidth = 100
    local buttonGap = 12
    local lineHeight = getTextManager():getFontHeight(FONT)

    local width = measureWidth(lines, padding)
    local textHeight = #lines * lineHeight + math.max(0, #lines - 1) * lineGap
    local buttonCount = #buttons
    local buttonsWidth = buttonCount * buttonWidth + math.max(0, buttonCount - 1) * buttonGap
    width = math.max(width, buttonsWidth + padding * 2)
    local height = padding + textHeight + padding + buttonHeight + padding

    local x = (getCore():getScreenWidth() - width) / 2
    local y = (getCore():getScreenHeight() - height) / 2

    local panel = ISPanel:new(x, y, width, height)
    panel.backgroundColor = { r = 0, g = 0, b = 0, a = 0.88 }
    panel.borderColor = { r = 0.55, g = 0.55, b = 0.55, a = 1 }
    panel.moveWithMouse = false
    panel.lines = lines
    panel.prerender = function(self)
        self:drawRect(
            0, 0, self:getWidth(), self:getHeight(),
            self.backgroundColor.a,
            self.backgroundColor.r,
            self.backgroundColor.g,
            self.backgroundColor.b
        )
        self:drawRectBorder(
            0, 0, self:getWidth(), self:getHeight(),
            self.borderColor.a,
            self.borderColor.r,
            self.borderColor.g,
            self.borderColor.b
        )

        local drawY = padding
        for _, line in ipairs(self.lines) do
            self:drawTextCentre(
                line, self:getWidth() / 2, drawY, 1, 1, 1, 1, FONT
            )
            drawY = drawY + lineHeight + lineGap
        end
    end
    panel:initialise()

    local totalWidth = buttonsWidth
    local buttonX = (width - totalWidth) / 2
    local buttonY = height - padding - buttonHeight
    for _, spec in ipairs(buttons) do
        local button = ISButton:new(
            buttonX, buttonY, buttonWidth, buttonHeight,
            spec.text, spec.target, spec.onclick
        )
        button.internal = spec.internal
        button:initialise()
        button:instantiate()
        if spec.accept then
            button:enableAcceptColor()
        else
            button:enableCancelColor()
        end

        -- Close the panel before running the action.
        local originalTarget = spec.target
        local originalOnClick = spec.onclick
        button.onclick = function(_, clicked)
            panel:setVisible(false)
            panel:removeFromUIManager()
            if originalOnClick then
                originalOnClick(originalTarget, clicked)
            end
        end

        panel:addChild(button)
        buttonX = buttonX + buttonWidth + buttonGap
    end

    panel:addToUIManager()
    return panel
end

function PzCore:showMessage(lines)
    self:showDialog(lines, {
        {
            text = getText("UI_Ok"),
            internal = "OK",
            target = self,
            onclick = function(_, _) end,
            accept = true,
        },
    })
end

function PzCore:checkSetup()
    local active, reason = agentStatus()
    if active then
        if not self.reportedActive then
            self.reportedActive = true
            print("[PzCore] agent active v" .. self.version)
        end
        return
    end

    if self.prompted then
        return
    end
    self.prompted = true

    print("[PzCore] agent not active (" .. tostring(reason) .. ")")

    local path, dir = setupCommandPath()
    if path then
        print("[PzCore] installer: " .. path)
        self:showDialog({
            "The PzCore mod is enabled, but the Java agent is not installed yet.",
            "",
            "One-time setup:",
            "1. Open this folder in Explorer:",
            dir .. "\\install",
            "2. Run Run-PzCore-Setup.cmd",
            "3. It waits for Project Zomboid to close, installs the agent,",
            "   then restarts the game automatically.",
            "",
            "After that, turning the mod off restores the original launcher",
            "on the next restart; turning it on applies the agent again.",
            "Heap size is set in Zomboid\\PzCore\\config.ini (ram=8g).",
            "",
            "Project Zomboid's Lua sandbox does not allow the mod to run",
            "a local .cmd, so this one step must be started by you.",
        }, {
            {
                text = getText("UI_Ok"),
                internal = "OK",
                target = self,
                onclick = function(_, _) end,
                accept = true,
            },
        })
    else
        self:showMessage({
            "The PzCore mod is enabled, but the Java agent is not installed yet.",
            "",
            "The mod folder could not be resolved.",
            "Re-enable or reinstall the mod, then restart.",
        })
    end
end

print("[PzCore] mod loaded v" .. PzCore.version)

Events.OnMainMenuEnter.Add(function()
    PzCore:checkSetup()
end)

Events.OnGameStart.Add(function()
    print("[PzCore] game started v" .. PzCore.version)
end)
