; The installer of the Windows app. "/S" installs without questions.
Unicode true
ManifestDPIAware true
; FAST=1 windows/build.sh ... makes a bigger file in a few seconds, for trying things out.
!ifdef FAST
SetCompress off
!else
SetCompressor /SOLID lzma
!endif
!include MUI2.nsh
!include x64.nsh
!include FileFunc.nsh
!define KEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\Sonora"
!define LINK "Sonora Music Player.lnk"
Name "Sonora"
SetFont "Segoe UI" 9
OutFile "${OUT}"
InstallDir "$PROGRAMFILES64\Sonora"
RequestExecutionLevel admin
VIProductVersion "${VERSION}.0"
VIAddVersionKey ProductName "Sonora"
VIAddVersionKey FileDescription "Sonora setup"
VIAddVersionKey FileVersion "${VERSION}"
VIAddVersionKey ProductVersion "${VERSION}"
VIAddVersionKey LegalCopyright ""
!define MUI_ICON "${FROM}/sonora.ico"
!define MUI_UNICON "${FROM}/sonora.ico"
!define MUI_WELCOMEFINISHPAGE_BITMAP "${SETUP}"
!define MUI_UNWELCOMEFINISHPAGE_BITMAP "${SETUP}"
!define MUI_WELCOMEPAGE_TITLE "Sonora ${VERSION}"
!define MUI_WELCOMEPAGE_TEXT "A music player that syncs with your phone over Wi-Fi.$\r$\n$\r$\nIf Sonora is open, it is closed first. Your playlists, likes and settings stay."
!define MUI_FINISHPAGE_TITLE "Sonora is installed"
!define MUI_FINISHPAGE_TEXT "You find it in the Start menu as Sonora Music Player."
BrandingText " "
!define MUI_FINISHPAGE_RUN
!define MUI_FINISHPAGE_RUN_TEXT "Open Sonora"
!define MUI_FINISHPAGE_RUN_FUNCTION Open
!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "English"

; Through the desktop, so that Sonora does not run with the rights of the installer.
Function Open
  Exec '"$WINDIR\explorer.exe" "$SMPROGRAMS\${LINK}"'
FunctionEnd

!macro CLOSE
  ; Asks a running Sonora to quit, and insists only after five seconds. A plain close would only hide it.
  ${If} ${FileExists} "$INSTDIR\Sonora.exe"
    nsExec::Exec /TIMEOUT=8000 '"$INSTDIR\Sonora.exe" --quit'
    Pop $0
    Sleep 1500
  ${EndIf}
  nsExec::Exec 'taskkill /IM Sonora.exe'
  Pop $0
  ${If} $0 == 0
    Sleep 5000
    nsExec::Exec 'taskkill /F /IM Sonora.exe'
    Pop $0
    Sleep 500
  ${EndIf}
!macroend

!macro RULES
  nsExec::Exec 'netsh advfirewall firewall delete rule name="Sonora sync with your phone"'
  Pop $0
!macroend

Function .onInit
  ${IfNot} ${RunningX64}
    MessageBox MB_ICONSTOP "Sonora needs a 64-bit Windows 10 or 11." /SD IDOK
    Abort
  ${EndIf}
  SetRegView 64
  SetShellVarContext all
FunctionEnd

Section
  !insertmacro CLOSE
  ; The programs of the version before go completely. The library lies elsewhere and stays.
  RMDir /r "$INSTDIR\app"
  RMDir /r "$INSTDIR\runtime"
  RMDir /r "$INSTDIR\resources"
  SetOutPath "$INSTDIR"
  ClearErrors
  File /r "${FROM}/*"
  ${If} ${Errors}
    MessageBox MB_ICONSTOP "Some files could not be written. Close Sonora and try again." /SD IDOK
    Abort
  ${EndIf}
  nsExec::Exec '"$INSTDIR\Sonora.exe" --shortcut "$SMPROGRAMS\${LINK}"'
  Pop $0
  ${If} $0 != 0
    CreateShortcut "$SMPROGRAMS\${LINK}" "$INSTDIR\Sonora.exe"
  ${EndIf}
  ; Makes every start faster. Nothing is lost if it fails.
  DetailPrint "Preparing Sonora for fast starts"
  nsExec::Exec /TIMEOUT=90000 '"$INSTDIR\Sonora.exe" --prepare'
  Pop $0
  ${If} $0 != 0
    Delete "$INSTDIR\app\classes.jsa"
  ${EndIf}
  ; Only devices on the same network may knock, and Sonora itself lets in paired phones only.
  !insertmacro RULES
  nsExec::Exec 'netsh advfirewall firewall add rule name="Sonora sync with your phone" dir=in action=allow program="$INSTDIR\Sonora.exe" protocol=TCP localport=47655-47659 remoteip=localsubnet profile=any'
  Pop $0
  nsExec::Exec 'netsh advfirewall firewall add rule name="Sonora sync with your phone" dir=in action=allow program="$INSTDIR\Sonora.exe" protocol=UDP localport=47655-47659 remoteip=localsubnet profile=any'
  Pop $0
  WriteUninstaller "$INSTDIR\Uninstall.exe"
  WriteRegStr HKLM "${KEY}" DisplayName "Sonora"
  WriteRegStr HKLM "${KEY}" DisplayVersion "${VERSION}"
  WriteRegStr HKLM "${KEY}" DisplayIcon "$INSTDIR\Sonora.exe"
  WriteRegStr HKLM "${KEY}" Publisher "Sonora"
  WriteRegStr HKLM "${KEY}" InstallLocation "$INSTDIR"
  WriteRegStr HKLM "${KEY}" UninstallString '"$INSTDIR\Uninstall.exe"'
  WriteRegStr HKLM "${KEY}" QuietUninstallString '"$INSTDIR\Uninstall.exe" /S'
  WriteRegDWORD HKLM "${KEY}" EstimatedSize ${SIZE}
  WriteRegDWORD HKLM "${KEY}" NoModify 1
  WriteRegDWORD HKLM "${KEY}" NoRepair 1
SectionEnd

Function un.onInit
  SetRegView 64
  SetShellVarContext all
FunctionEnd

Section Uninstall
  !insertmacro CLOSE
  !insertmacro RULES
  Delete "$SMPROGRAMS\${LINK}"
  RMDir /r "$INSTDIR\app"
  RMDir /r "$INSTDIR\runtime"
  RMDir /r "$INSTDIR\resources"
  Delete "$INSTDIR\Sonora.exe"
  Delete "$INSTDIR\sonora.ico"
  Delete "$INSTDIR\Uninstall.exe"
  RMDir "$INSTDIR"
  DeleteRegKey HKLM "${KEY}"
  SetShellVarContext current
  MessageBox MB_YESNO|MB_ICONQUESTION|MB_DEFBUTTON2 "Also delete your playlists, likes and settings on this PC?$\r$\n$\r$\nMusic files in your Music folder stay in any case." /SD IDNO IDNO keep
    RMDir /r "$LOCALAPPDATA\Sonora"
  keep:
SectionEnd
