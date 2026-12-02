package com.example.ui.components

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Radio
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.example.R
import com.example.ui.theme.*

@Composable
fun AddCustomStationDialog(
    onDismiss: () -> Unit,
    onSubmit: (
        name: String,
        url: String,
        tags: String,
        addToFavorites: Boolean,
        playImmediately: Boolean,
        onError: (String) -> Unit
    ) -> Unit
) {
    var streamUrl by remember { mutableStateOf("") }
    var stationName by remember { mutableStateOf("") }
    var tags by remember { mutableStateOf("") }
    var addToFavorites by remember { mutableStateOf(true) }
    var urlError by remember { mutableStateOf<String?>(null) }
    val view = LocalView.current

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("add_custom_station_dialog"),
            shape = RoundedCornerShape(20.dp),
            color = NightSurface,
            border = BorderStroke(1.dp, NightOutline)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "CUSTOM STREAM",
                            style = MaterialTheme.typography.labelSmall,
                            color = WarmGold
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = stringResource(R.string.custom_station_title),
                            style = MaterialTheme.typography.headlineSmall,
                            color = NightOnCanvas
                        )
                    }

                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close",
                            tint = NightOnSurfaceMuted
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                OutlinedTextField(
                    value = streamUrl,
                    onValueChange = {
                        streamUrl = it
                        if (urlError != null) urlError = null
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("custom_url_input"),
                    label = { Text(stringResource(R.string.custom_station_url_label)) },
                    placeholder = { Text(stringResource(R.string.custom_station_url_hint)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.Link,
                            contentDescription = null,
                            tint = WarmGold
                        )
                    },
                    isError = urlError != null,
                    supportingText = urlError?.let { err ->
                        { Text(err, color = NightError) }
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Next
                    ),
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = NightCanvas,
                        unfocusedContainerColor = NightCanvas,
                        focusedBorderColor = WarmGold,
                        unfocusedBorderColor = NightOutline,
                        errorBorderColor = NightError,
                        focusedTextColor = NightOnCanvas,
                        unfocusedTextColor = NightOnCanvas,
                        cursorColor = WarmGold
                    )
                )

                Spacer(modifier = Modifier.height(10.dp))

                OutlinedTextField(
                    value = stationName,
                    onValueChange = { stationName = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("custom_name_input"),
                    label = { Text(stringResource(R.string.custom_station_name_label)) },
                    placeholder = { Text(stringResource(R.string.custom_station_name_hint)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.Radio,
                            contentDescription = null,
                            tint = NightOnSurfaceMuted
                        )
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = NightCanvas,
                        unfocusedContainerColor = NightCanvas,
                        focusedBorderColor = WarmGold,
                        unfocusedBorderColor = NightOutline,
                        focusedTextColor = NightOnCanvas,
                        unfocusedTextColor = NightOnCanvas,
                        cursorColor = WarmGold
                    )
                )

                Spacer(modifier = Modifier.height(10.dp))

                OutlinedTextField(
                    value = tags,
                    onValueChange = { tags = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("custom_tags_input"),
                    label = { Text(stringResource(R.string.custom_station_tags_label)) },
                    placeholder = { Text(stringResource(R.string.custom_station_tags_hint)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.Tag,
                            contentDescription = null,
                            tint = NightOnSurfaceMuted
                        )
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = NightCanvas,
                        unfocusedContainerColor = NightCanvas,
                        focusedBorderColor = WarmGold,
                        unfocusedBorderColor = NightOutline,
                        focusedTextColor = NightOnCanvas,
                        unfocusedTextColor = NightOnCanvas,
                        cursorColor = WarmGold
                    )
                )

                Spacer(modifier = Modifier.height(12.dp))

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = NightCanvas,
                    border = BorderStroke(0.75.dp, NightOutline)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.custom_station_favorite_toggle),
                            style = MaterialTheme.typography.bodyMedium,
                            color = NightOnCanvas
                        )
                        Switch(
                            checked = addToFavorites,
                            onCheckedChange = {
                                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                addToFavorites = it
                            },
                            modifier = Modifier.testTag("custom_favorite_switch"),
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = NightOnAccent,
                                checkedTrackColor = WarmGold,
                                uncheckedThumbColor = NightOnSurfaceMuted,
                                uncheckedTrackColor = NightSurfaceElevated
                            )
                        )
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            onSubmit(stationName, streamUrl, tags, addToFavorites, false) { err ->
                                urlError = err
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("custom_save_button"),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, NightOutline),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = NightOnCanvas)
                    ) {
                        Text(stringResource(R.string.custom_station_save))
                    }

                    Button(
                        onClick = {
                            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                            onSubmit(stationName, streamUrl, tags, addToFavorites, true) { err ->
                                urlError = err
                            }
                        },
                        modifier = Modifier
                            .weight(1.4f)
                            .height(48.dp)
                            .testTag("custom_save_play_button"),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = WarmGold,
                            contentColor = NightOnAccent
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.custom_station_save_play))
                    }
                }
            }
        }
    }
}
