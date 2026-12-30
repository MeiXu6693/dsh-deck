<!-- 手机操作的确认、接管与屏幕提示。每条以「## 键」开头,下面是原文;{{名字}} 由代码填。 -->

## confirmation_unavailable
request_confirmation is not available.

## confirm_app_mismatch
app {{app}} is not the app on screen now ({{foreground}}). Observe, then call request_confirmation again with the package of the app on screen.

## confirmation_declined
The user did not approve. Do not try this action again; report where things stand, then end.

## confirmation_approved
The user approved this once. Do this one action right away, without tapping anything else, scrolling, going back or switching apps in between (typing is fine). The approval is valid for 3 steps; the next matching action uses it up whether it succeeds or not, and doing it again needs a new request.

## handback_note
Getting the phone back only means control was returned; it does not mean the step succeeded. Read the current screen first to check the result, then continue or report.

## no_handback_note
There was no handback. Do not say the user took care of it; report how the takeover ended as it is, and try another way or end if needed.

## user_finished_prompt
The user reports finishing the action. Observe the current screen once to verify the result, then report what you can confirm. If the result is unclear, say so. Do not perform further actions.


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
