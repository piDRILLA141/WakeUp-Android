package ru.podyom

import android.view.inspector.WindowInspector
import androidx.compose.ui.test.*
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.filters.SdkSuppress
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import ru.podyom.core.*
import ru.podyom.ui.*

@RunWith(AndroidJUnit4::class)
class EditorTest {
    @get:Rule val compose = createComposeRule()
    @Test fun editedTimeIsCommittedOnlyBySave() {
        var saved: AlarmPlan? = null
        compose.setContent { PodyomTheme { AlarmEditor(AlarmPlan("test"),PrivateAlarm(),{}, {plan,_->saved=plan}) } }
        compose.onNodeWithText("Время · ЧЧ:ММ").performTextReplacement("06:45")
        compose.onNodeWithText("Время · ЧЧ:ММ").assertTextContains("06:45").performImeAction()
        compose.runOnIdle { assertNull(saved) }
        compose.onNodeWithText("Сохранить будильник").assertIsDisplayed().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.runOnIdle {assertEquals(6,saved!!.hour);assertEquals(45,saved!!.minute)}
    }

    @Test fun draftRestorationKeepsTheEditedNameAndTime() {
        val restoration = StateRestorationTester(compose)
        var saved: Pair<AlarmPlan, PrivateAlarm>? = null
        restoration.setContent {
            PodyomTheme {
                AlarmEditor(AlarmPlan("restored-editor"), PrivateAlarm(), {}, { plan, profile -> saved = plan to profile })
            }
        }
        compose.onNodeWithText("Название").performTextReplacement("Мой черновик")
        val time = compose.onNodeWithText("Время · ЧЧ:ММ")
        time.performTextReplacement("06:25")
        time.performImeAction()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Мой черновик").assertExists()
        compose.onNodeWithText("Время · ЧЧ:ММ").assertTextContains("06:25")
        compose.onNodeWithText("Сохранить будильник").performClick()
        compose.runOnIdle {
            assertEquals(6, saved?.first?.hour)
            assertEquals(25, saved?.first?.minute)
            assertEquals("Мой черновик", saved?.second?.title)
        }
    }
    @SdkSuppress(minSdkVersion = 29)
    @Test fun keyboardDoesNotCoverTheSaveActionAndTheTimeRemainsEditable() {
        var saved: AlarmPlan? = null
        compose.setContent { PodyomTheme {
            AlarmEditor(AlarmPlan("ime-fixture"), PrivateAlarm(), {}, { plan, _ -> saved = plan })
        } }
        val field = compose.onNodeWithText("Время · ЧЧ:ММ")
        field.performTouchInput { click() }
        compose.waitUntil(8_000) {
            compose.runOnIdle {
                WindowInspector.getGlobalWindowViews().any { view ->
                    ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true
                }
            }
        }
        field.performTextReplacement("845")
        field.assertTextContains("08:45")
        compose.onNodeWithText("Сохранить будильник").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(8, saved?.hour); assertEquals(45, saved?.minute) }
    }

    @Test fun practiceOpensInTheEditorAndClosesWithoutSavingAnAlarm() {
        var saved = false
        compose.setContent {
            PodyomTheme {
                AlarmEditor(AlarmPlan("practice-editor"), PrivateAlarm(), {}, { _, _ -> saved = true })
            }
        }
        compose.onNodeWithTag("editor-content").performScrollToNode(hasText("Попробовать задание"))
        compose.onNodeWithText("Попробовать задание").performScrollTo().performClick()
        compose.onNodeWithText("Пробное задание · Математика").assertIsDisplayed()
        compose.onNodeWithText("Закрыть пробу").performScrollTo().performClick()
        compose.onNodeWithText("Сохранить будильник").assertExists()
        compose.runOnIdle { assertFalse(saved) }
    }

    @Test fun closingEditorDoesNotCreateAlarm() {
        var saved=false;var closed=false
        compose.setContent { PodyomTheme { AlarmEditor(AlarmPlan("test"),PrivateAlarm(),{closed=true},{_,_->saved=true}) } }
        compose.onNodeWithContentDescription("Закрыть редактор").performClick()
        compose.runOnIdle {assertTrue(closed);assertFalse(saved)}
    }
}
