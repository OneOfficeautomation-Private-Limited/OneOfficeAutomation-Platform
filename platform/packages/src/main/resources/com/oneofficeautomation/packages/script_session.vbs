' A VBScript session for OOA (Scripts > Open VBScript session): one cscript process kept for the steps of a run.
' Each request is one line on standard input: its fields joined by character 1, each character written as 4 hex
' digits, so any language survives the console's code page. Fields: operation, code or function name, variable whose
' value to return, number of arguments, then the arguments (n = number literal, b = True/False, e = Empty, s = text).
' The arguments are in the global array OoaArguments: a step's code reads them there, a function call passes them.
' Each answer is the result marker, then 1 or 0 (worked or failed), character 1 and the value or error, in hex.
' ExecuteGlobal runs a step's code in global scope, so what one step defines stays for the next.
Dim ooaLine, ooaParts, OoaArguments
OoaArguments = Array()

Function OoaHex(s)
  Dim i, h
  h = ""
  For i = 1 To Len(s)
    h = h & Right("000" & Hex(AscW(Mid(s, i, 1))), 4)
  Next
  OoaHex = h
End Function

Function OoaUnhex(h)
  Dim i, s
  s = ""
  For i = 1 To Len(h) - 3 Step 4
    s = s & ChrW(CLng("&H" & Mid(h, i, 4)))
  Next
  OoaUnhex = s
End Function

Sub OoaSend(ok, text)
  WScript.StdOut.WriteLine "__OOA_RESULT__" & OoaHex(ok & ChrW(1) & text)
End Sub

Function OoaText(v)
  Dim i, t
  If IsObject(v) Then
    OoaText = "[" & TypeName(v) & "]"
  ElseIf IsArray(v) Then
    t = ""
    For i = LBound(v) To UBound(v)
      If i > LBound(v) Then t = t & vbLf
      If IsObject(v(i)) Then t = t & "[" & TypeName(v(i)) & "]" Else t = t & CStr(v(i) & "")
    Next
    OoaText = t
  ElseIf IsNull(v) Or IsEmpty(v) Then
    OoaText = ""
  Else
    OoaText = CStr(v)
  End If
End Function

' Evaluates an expression once; Array() holds an object as well as a plain value, so no Set is needed up front.
Sub OoaValue(expr, ByRef r)
  Dim box
  box = Eval("Array(" & expr & ")")
  If IsObject(box(0)) Then
    Set r = box(0)
  Else
    r = box(0)
  End If
End Sub

Sub OoaReadArguments()
  Dim n, i, a, list()
  n = CInt(ooaParts(3))
  If n = 0 Then
    OoaArguments = Array()
    Exit Sub
  End If
  ReDim list(n - 1)
  For i = 0 To n - 1
    a = ooaParts(4 + i)
    Select Case Left(a, 1)
      Case "n", "b": list(i) = Eval(Mid(a, 2))
      Case "e": list(i) = Empty
      Case Else: list(i) = Mid(a, 2)
    End Select
  Next
  OoaArguments = list
End Sub

Sub OoaHandle()
  Dim r, i, expr, msg
  r = Empty
  On Error Resume Next
  OoaReadArguments
  Select Case ooaParts(0)
    Case "exec"
      ExecuteGlobal ooaParts(1)
    Case "call"
      expr = ooaParts(1) & "("
      For i = 0 To UBound(OoaArguments)
        If i > 0 Then expr = expr & ", "
        expr = expr & "OoaArguments(" & i & ")"
      Next
      expr = expr & ")"
      OoaValue expr, r
    Case "ping"
    Case Else
      Err.Raise 5, , "unknown request " & ooaParts(0)
  End Select
  If Err.Number = 0 And Len(ooaParts(2)) > 0 Then OoaValue ooaParts(2), r
  If Err.Number <> 0 Then
    msg = "Error " & Err.Number & ": " & Err.Description
    Err.Clear
    OoaSend "0", msg
  Else
    OoaSend "1", OoaText(r)
  End If
End Sub

OoaSend "1", "VBScript " & ScriptEngineMajorVersion & "." & ScriptEngineMinorVersion
Do While Not WScript.StdIn.AtEndOfStream
  ooaLine = WScript.StdIn.ReadLine
  If Len(ooaLine) > 0 Then
    ooaParts = Split(OoaUnhex(ooaLine), ChrW(1))
    If ooaParts(0) = "quit" Then
      OoaSend "1", ""
      Exit Do
    End If
    OoaHandle
  End If
Loop
