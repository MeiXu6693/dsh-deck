<!-- 手机操作的确认、接管与屏幕提示。每条以「## 键」开头,下面是原文;{{名字}} 由代码填。 -->

## confirmation_unavailable
request_confirmation is not available.

## confirm_app_mismatch
app {{app}} is not the app on screen now ({{foreground}}). Observe, then call request_confirmation again with the package of the app on screen.

## batch.mixed_surface
These steps act on more than one screen ({{surfaces}}); one do_steps call stays on one screen. Nothing was run: split them into separate calls, one screen per batch.

## confirmation_declined
The user did not approve. Do not try this action again; report where things stand, then end.

## confirmation_approved
The user approved this once. Do this one action right away, without tapping anything else, scrolling, going back or switching apps in between (typing is fine). The approval is valid for 3 steps; the next matching action uses it up whether it succeeds or not, and doing it again needs a new request.

## handback_note
Getting the phone back only means control was returned; it does not mean the step succeeded. Read the current screen first to check the result, then continue or report.

## no_handback_note
There was no handback. Do not say the user took care of it; report how the takeover ended as it is, and try another way or end if needed.

## user_finished_prompt
The user says they finished it themselves. Only observe to read the app's current state and check: if it is confirmed done, answer the user directly with what you read; if you cannot confirm it, call end_not_done. Do nothing else.


## user_screen.sent
The user just captured the screen they are looking at ({{app}}, {{time}}), with no words.

## user_screen.sent_with_words
The user just captured the screen they are looking at ({{app}}, {{time}}), with these words: {{words}}

## user_screen.blocked
The user tried to send you the screen they are looking at ({{app}}, {{time}}), but that page does not allow screenshots, so neither the image nor its text was captured; no words.

## user_screen.blocked_with_words
The user tried to send you the screen they are looking at ({{app}}, {{time}}), but that page does not allow screenshots, so neither the image nor its text was captured; with these words: {{words}}

## user_screen.missing
The user sent a screen they were looking at ({{id}}), but that screenshot is no longer available.

## user_screen.earlier
(Screen {{id}} the user sent earlier: {{app}}, {{time}}; the screen begins with 「{{gist}}」)

## user_screen.earlier_blank
(Screen {{id}} the user sent earlier: {{app}}, {{time}}; no text was read on it)

## user_screen.earlier_blocked
(The user tried to send a screen earlier: {{app}}, {{time}}; that page does not allow screenshots, so nothing was captured)

## user_screen.detail
Screen id: {{id}}
App: {{app}}{{package}}
Captured at: {{time}}
Text on the screen (each line starts with the position of its centre x,y, 0–999, top-left is 0,0; in a chat, bubbles on the left are from the other person and bubbles on the right are the user's own):
{{lines}}

## user_screen.no_text
No text was read on the screen.

## user_screen.ask_vision
You cannot see this image. To learn anything beyond the text (icons, pictures, colours, layout), ask the vision model with view_user_screen and your question.

## user_screen.no_words
The user sent only this screen, without words. Work out from the screen what they most likely want. If it only needs an answer, reading, looking something up or searching (nothing gets written or changed anywhere), just do it. If it would write or change something (save an entry in another app, send, post, book, pay, delete, change a setting…), first ask once with ask_user, in one line, what you plan to do, with short options such as 「Log it」/「No thanks」, and go ahead only if they agree. If you do not know which app they use for that kind of job, ask in the same question, and remember their choice if you can save memories.

## user_screen.blocked_reply
The page did not allow screenshots, so you cannot see it. Say so in one line and ask the user to switch to another page and send again, or to just tell you what to do.
