import {inject} from '@angular/core';
import {type CanActivateFn, Router} from '@angular/router';

import {UserService} from '../../../features/settings/user-management/user.service';

export const AdminGuard: CanActivateFn = () => {
  const router = inject(Router);
  return inject(UserService).currentUser()?.permissions.admin ? true : router.createUrlTree(['/dashboard']);
};
